package cn.procsl.ping.boot.file.service;

import cn.procsl.ping.boot.file.config.FileProperties;
import cn.procsl.ping.boot.file.domain.FileException;
import cn.procsl.ping.boot.file.domain.FileMetadata;
import cn.procsl.ping.boot.file.domain.FilePaths;
import cn.procsl.ping.boot.file.repository.FileMetadataRepository;
import cn.procsl.ping.boot.file.storage.FileStorageBackend;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

@Slf4j
public class FileStorage {

    private final List<Mount> mounts;
    private final FileMetadataRepository repository;
    private final TransactionTemplate transactions;
    private final String tempDir;
    private final Duration tempTtl;
    private final long maxSize;
    private final int cleanBatchSize;

    public FileStorage(Map<String, FileStorageBackend> mountBackends,
                       FileMetadataRepository repository,
                       PlatformTransactionManager transactionManager,
                       FileProperties properties) {
        if (mountBackends == null || mountBackends.isEmpty()) {
            throw new IllegalArgumentException("文件存储挂载不能为空");
        }
        List<Mount> sorted = new ArrayList<>();
        for (Map.Entry<String, FileStorageBackend> entry : mountBackends.entrySet()) {
            if (entry.getValue() == null) {
                throw new IllegalArgumentException("挂载存储实现不能为空: " + entry.getKey());
            }
            sorted.add(new Mount(FilePaths.normalizeDirectory(entry.getKey()), entry.getValue()));
        }
        sorted.sort(Comparator.comparingInt((Mount m) -> m.path().length()).reversed());
        this.mounts = List.copyOf(sorted);
        this.repository = repository;
        this.transactions = new TransactionTemplate(transactionManager);
        this.tempDir = FilePaths.normalizeDirectory(properties.getTempDir());
        this.tempTtl = properties.getTempTtl();
        this.maxSize = Math.max(1, properties.getMaxSize().toBytes());
        this.cleanBatchSize = Math.max(10, Math.min(properties.getTempCleanBatchSize(), 5000));
    }

    public InputStream open(String path) {
        return open(path, 0, -1);
    }

    public InputStream open(String path, long offset, long length) {
        if (offset < 0 || length < -1) {
            throw new FileException(400, "INVALID_ARGUMENT", "读取区间参数非法");
        }
        FileMetadata row = stat(path);
        Target target = resolve(row.getPath());
        if (target.key().isEmpty()) {
            throw FileException.notFound();
        }
        return target.backend().open(target.key(), offset, length);
    }

    public OutputStream create(String path) {
        String target = FilePaths.normalize(path);
        return create(target, FileMetadata.normalizeContentType(null, FilePaths.fileName(target)));
    }

    public OutputStream create(String path, String contentType) {
        String target = FilePaths.normalize(path);
        String type = FileMetadata.normalizeContentType(contentType, FilePaths.fileName(target));
        Target mountTarget = resolve(target);
        if (mountTarget.key().isEmpty()) {
            throw new FileException(400, "INVALID_PATH", "不能将挂载根目录作为文件写入");
        }
        OutputStream raw = mountTarget.backend().create(mountTarget.key(), type);
        return new MetadataOutputStream(raw, target, type);
    }

    public FileMetadata stat(String path) {
        String target = FilePaths.normalize(path);
        FileMetadata row = this.repository.findById(target).orElse(null);
        if (row == null) {
            throw FileException.notFound();
        }
        if (row.isExpired(Instant.now())) {
            deleteQuietly(target);
            throw FileException.notFound();
        }
        return row;
    }

    public boolean exists(String path) {
        try {
            stat(path);
            return true;
        } catch (FileException error) {
            if (error.getStatusCode() == 404) {
                return false;
            }
            throw error;
        }
    }

    public void delete(String path) {
        String target = FilePaths.normalize(path);
        Target mountTarget = resolve(target);
        if (mountTarget.key().isEmpty()) {
            throw new FileException(400, "INVALID_PATH", "不能删除挂载根目录");
        }
        mountTarget.backend().delete(mountTarget.key());
        this.transactions.executeWithoutResult(status -> deleteRowInTx(target));
    }

    public void copy(String sourcePath, String targetPath) {
        String source = FilePaths.normalize(sourcePath);
        String target = FilePaths.normalize(targetPath);
        FileMetadata sourceRow = stat(source);
        if (source.equals(target)) {
            return;
        }
        ContentDigest digest = transferPhysical(source, target, sourceRow.getContentType());
        sourceRow.verifyContent(digest.size(), digest.sha256());
        FileMetadata copy = sourceRow.copiedTo(target, this.tempDir, this.tempTtl, Instant.now());
        try {
            this.transactions.executeWithoutResult(status -> {
                this.repository.save(copy);
                this.repository.flush();
            });
        } catch (RuntimeException error) {
            deletePhysicalQuietly(target);
            throw error;
        }
    }

    public void move(String sourcePath, String targetPath) {
        String source = FilePaths.normalize(sourcePath);
        String target = FilePaths.normalize(targetPath);
        FileMetadata sourceRow = stat(source);
        if (source.equals(target)) {
            return;
        }
        ContentDigest digest = transferPhysical(source, target, sourceRow.getContentType());
        sourceRow.verifyContent(digest.size(), digest.sha256());
        FileMetadata moved = sourceRow.movedTo(target, this.tempDir, this.tempTtl, Instant.now());
        try {
            this.transactions.executeWithoutResult(status -> {
                this.repository.save(moved);
                this.repository.findById(source).ifPresent(this.repository::delete);
                this.repository.flush();
            });
        } catch (RuntimeException error) {
            deletePhysicalQuietly(target);
            throw error;
        }
        deletePhysicalQuietly(source);
    }

    void cleanExpired() {
        for (int round = 0; round < 20; round++) {
            List<FileMetadata> expired = findExpired(this.cleanBatchSize);
            if (expired.isEmpty()) {
                return;
            }
            for (FileMetadata row : expired) {
                deleteQuietly(row.getPath());
            }
        }
    }

    private List<FileMetadata> findExpired(int limit) {
        Specification<FileMetadata> spec = (root, query, cb) ->
            cb.lessThanOrEqualTo(root.get("expiresAt"), Instant.now());
        return this.repository.findAll(spec,
            PageRequest.of(0, limit, Sort.by(Sort.Direction.ASC, "expiresAt"))).getContent();
    }

    private ContentDigest transferPhysical(String source, String target, String contentType) {
        Target sourceMount = resolve(source);
        Target targetMount = resolve(target);
        MessageDigest sha256 = newDigest();
        long size = 0;
        byte[] buffer = new byte[64 * 1024];
        try (InputStream input = sourceMount.backend().open(sourceMount.key(), 0, -1);
             OutputStream output = targetMount.backend().create(targetMount.key(), contentType)) {
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (count == 0) {
                    continue;
                }
                if (size > this.maxSize - count) {
                    throw FileException.tooLarge(this.maxSize);
                }
                output.write(buffer, 0, count);
                sha256.update(buffer, 0, count);
                size += count;
            }
        } catch (IOException error) {
            deletePhysicalQuietly(target);
            throw new FileException(500, "FILE_IO_ERROR", "文件复制失败: " + error.getMessage(), error);
        } catch (RuntimeException error) {
            deletePhysicalQuietly(target);
            throw error;
        }
        return new ContentDigest(size, HexFormat.of().formatHex(sha256.digest()));
    }

    private void deleteRowInTx(String path) {
        this.repository.findById(path).ifPresent(row -> {
            this.repository.delete(row);
            this.repository.flush();
        });
    }

    private void deleteQuietly(String path) {
        try {
            delete(path);
        } catch (RuntimeException error) {
            log.warn("清理无效或过期文件失败: {}", path, error);
        }
    }

    private void deletePhysicalQuietly(String path) {
        try {
            Target target = resolve(path);
            if (!target.key().isEmpty()) {
                target.backend().delete(target.key());
            }
        } catch (RuntimeException error) {
            log.warn("清理物理文件失败: {}", path, error);
        }
    }

    private Target resolve(String path) {
        String normalized = FilePaths.normalize(path);
        for (Mount mount : this.mounts) {
            if ("/".equals(mount.path())) {
                return new Target(mount.backend(), normalized.substring(1));
            }
            if (normalized.equals(mount.path())) {
                return new Target(mount.backend(), "");
            }
            if (normalized.startsWith(mount.path() + "/")) {
                return new Target(mount.backend(), normalized.substring(mount.path().length() + 1));
            }
        }
        throw new FileException(500, "INVALID_STORAGE_CONFIG", "没有匹配的文件存储挂载");
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 不可用", error);
        }
    }

    private record Mount(String path, FileStorageBackend backend) {
    }

    private record Target(FileStorageBackend backend, String key) {
    }

    private record ContentDigest(long size, String sha256) {
    }

    private final class MetadataOutputStream extends OutputStream {

        private final OutputStream raw;
        private final String path;
        private final String contentType;
        private final MessageDigest sha256 = newDigest();
        private long size;
        private boolean failed;
        private boolean closed;

        private MetadataOutputStream(OutputStream raw, String path, String contentType) {
            this.raw = raw;
            this.path = path;
            this.contentType = contentType;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            if (closed) {
                throw new IOException("流已关闭");
            }
            if (len < 0 || size > maxSize - len) {
                failed = true;
                throw FileException.tooLarge(maxSize);
            }
            try {
                this.raw.write(b, off, len);
                this.sha256.update(b, off, len);
                this.size += len;
            } catch (IOException error) {
                this.failed = true;
                throw error;
            }
        }

        @Override
        public void flush() throws IOException {
            this.raw.flush();
        }

        @Override
        public void close() throws IOException {
            if (this.closed) {
                return;
            }
            this.closed = true;
            IOException closeError = null;
            try {
                this.raw.close();
            } catch (IOException error) {
                closeError = error;
            }
            if (this.failed || closeError != null) {
                deletePhysicalQuietly(this.path);
                if (closeError != null) {
                    throw closeError;
                }
                return;
            }
            if (this.size == 0) {
                deletePhysicalQuietly(this.path);
                throw new FileException(400, "INVALID_ARGUMENT", "文件内容不能为空");
            }
            String shaHex = HexFormat.of().formatHex(this.sha256.digest());
            try {
                FileStorage.this.transactions.executeWithoutResult(status -> {
                    FileMetadata row = repository.findById(this.path).orElse(null);
                    if (row == null) {
                        row = FileMetadata.uploaded(this.path, FilePaths.fileName(this.path), this.contentType,
                            this.size, shaHex, tempDir, tempTtl, Instant.now());
                    } else {
                        row.withNewContent(this.contentType, this.size, shaHex, tempDir, tempTtl, Instant.now());
                    }
                    repository.save(row);
                    repository.flush();
                });
            } catch (RuntimeException error) {
                deletePhysicalQuietly(this.path);
                throw error;
            }
        }
    }
}
