package cn.procsl.ping.boot.file.storage;

import cn.procsl.ping.boot.file.domain.FileException;
import cn.procsl.ping.boot.file.domain.FilePaths;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

public class LocalFileStorageBackend implements FileStorageBackend {

    private final Path rootDir;

    public LocalFileStorageBackend(Path rootDir) {
        this.rootDir = Objects.requireNonNull(rootDir, "rootDir 不能为空").toAbsolutePath().normalize();
    }

    @Override
    public InputStream open(String key, long offset, long length) {
        if (offset < 0 || length < -1) {
            throw new FileException(400, "INVALID_ARGUMENT", "读取区间参数非法");
        }
        Path file = resolve(key);
        if (!Files.isRegularFile(file)) {
            throw FileException.notFound();
        }
        try {
            long size = Files.size(file);
            InputStream input = Files.newInputStream(file);
            long position = Math.min(offset, size);
            input.skipNBytes(position);
            return length < 0 ? input : new BoundedInputStream(input, Math.min(length, size - position));
        } catch (IOException error) {
            throw ioError(error);
        }
    }

    @Override
    public OutputStream create(String key, String contentType) {
        Path target = resolve(key);
        try {
            Path parent = Objects.requireNonNull(target.getParent(), "父目录不能为空");
            Files.createDirectories(parent);
            Path temp = Files.createTempFile(parent, ".upload-", ".part");
            return new AtomicFileOutputStream(Files.newOutputStream(temp,
                StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING), temp, target);
        } catch (IOException error) {
            throw ioError(error);
        }
    }

    @Override
    public void delete(String key) {
        Path file = resolve(key);
        if (!Files.exists(file)) {
            return;
        }
        try {
            Files.delete(file);
        } catch (NoSuchFileException ignored) {
        } catch (DirectoryNotEmptyException error) {
            throw new FileException(409, "DIRECTORY_NOT_EMPTY", "目录不为空，不能删除", error);
        } catch (IOException error) {
            throw ioError(error);
        }
    }

    private Path resolve(String key) {
        if (key == null || key.isEmpty()) {
            throw new FileException(400, "INVALID_PATH", "文件存储 key 不能为空");
        }
        String normalized = FilePaths.normalize("/" + key).substring(1);
        Path resolved = rootDir.resolve(normalized).normalize();
        if (!resolved.startsWith(rootDir)) {
            throw new FileException(400, "INVALID_PATH", "存储路径越界");
        }
        return resolved;
    }

    private static void moveAtomically(Path temp, Path target) throws IOException {
        try {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } catch (AtomicMoveNotSupportedException error) {
            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING);
        }
    }

    private static FileException ioError(IOException error) {
        return new FileException(500, "FILE_IO_ERROR", "文件读写失败: " + error.getMessage(), error);
    }

    private static final class BoundedInputStream extends FilterInputStream {

        private long remaining;

        private BoundedInputStream(InputStream input, long remaining) {
            super(input);
            this.remaining = remaining;
        }

        @Override
        public int read() throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int value = super.read();
            if (value >= 0) {
                remaining--;
            }
            return value;
        }

        @Override
        public int read(byte[] buffer, int offset, int length) throws IOException {
            if (remaining <= 0) {
                return -1;
            }
            int count = super.read(buffer, offset, (int) Math.min(length, remaining));
            if (count > 0) {
                remaining -= count;
            }
            return count;
        }
    }

    private static final class AtomicFileOutputStream extends OutputStream {

        private final OutputStream delegate;
        private final Path temp;
        private final Path target;
        private boolean failed;
        private boolean closed;

        private AtomicFileOutputStream(OutputStream delegate, Path temp, Path target) {
            this.delegate = delegate;
            this.temp = temp;
            this.target = target;
        }

        @Override
        public void write(int b) throws IOException {
            write(new byte[]{(byte) b}, 0, 1);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            try {
                delegate.write(b, off, len);
            } catch (IOException error) {
                failed = true;
                throw error;
            }
        }

        @Override
        public void flush() throws IOException {
            delegate.flush();
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException closeError = null;
            try {
                delegate.close();
            } catch (IOException error) {
                closeError = error;
            }
            if (failed || closeError != null) {
                Files.deleteIfExists(temp);
                if (closeError != null) {
                    throw closeError;
                }
                return;
            }
            try {
                moveAtomically(temp, target);
            } catch (IOException error) {
                Files.deleteIfExists(temp);
                throw error;
            }
        }
    }
}
