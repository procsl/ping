package cn.procsl.ping.boot.agent.media;

import cn.procsl.ping.boot.agent.common.ServiceException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;

import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.HexFormat;

@Service
@Transactional
public class MediaFileService {

    private static final long DEFAULT_MAX_FILE_SIZE = 20L * 1024 * 1024;
    private static final Sort NEWEST_FIRST = Sort.by(Sort.Direction.DESC, "createdAt");

    private final JpaRepository<MediaFile, String> files;
    private final JpaSpecificationExecutor<MediaFile> fileSpecs;
    private final long maxFileSize;

    @Autowired
    public MediaFileService(JpaRepository<MediaFile, String> files,
                            JpaSpecificationExecutor<MediaFile> fileSpecs,
                            @Value("${ping.ai.file.max-size:20MB}") DataSize maxFileSize) {
        this(files, fileSpecs, maxFileSize.toBytes());
    }

    public MediaFileService(JpaRepository<MediaFile, String> files,
                            JpaSpecificationExecutor<MediaFile> fileSpecs,
                            long maxFileSize) {
        this.files = Objects.requireNonNull(files, "files 不能为空");
        this.fileSpecs = Objects.requireNonNull(fileSpecs, "fileSpecs 不能为空");
        this.maxFileSize = maxFileSize > 0 ? maxFileSize : DEFAULT_MAX_FILE_SIZE;
    }

    public FileInfo store(String originalFilename, String contentType, byte[] data) {
        if (data == null || data.length == 0) {
            throw invalid("文件内容不能为空");
        }
        if (data.length > this.maxFileSize) {
            throw new ServiceException(413, "FILE_TOO_LARGE",
                "文件超过大小限制: " + (this.maxFileSize / 1024) + " KB");
        }
        String normalizedType = normalizeContentType(contentType, originalFilename);
        String digest = sha256(data);
        Specification<MediaFile> reusableSpec = (root, query, cb) -> cb.and(
            cb.equal(root.get("sha256"), digest),
            cb.equal(root.get("contentType"), normalizedType));
        List<MediaFile> reusable = this.fileSpecs.findAll(
            reusableSpec, PageRequest.of(0, 1, NEWEST_FIRST)).getContent();
        if (!reusable.isEmpty()) {
            return reusable.getFirst().toInfo();
        }
        MediaFile entity = MediaFile.of(sanitizeFilename(originalFilename), normalizedType, data, digest);
        this.files.save(entity);
        return entity.toInfo();
    }

    @Transactional(readOnly = true)
    public MediaFile find(String fileId) {
        requireFileId(fileId);
        return this.files.findById(fileId).orElseThrow(() -> notFound(fileId));
    }

    @Transactional(readOnly = true)
    public FileInfo metadata(String fileId) {
        return this.find(fileId).toInfo();
    }

    @Transactional(readOnly = true)
    public List<FileInfo> describe(Collection<String> fileIds) {
        List<String> ids = cleanIds(fileIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        Specification<MediaFile> idsSpec = (root, query, cb) -> root.get("id").in(ids);
        Map<String, FileInfo> byId = new HashMap<>();
        for (MediaFile file : this.fileSpecs.findAll(idsSpec)) {
            byId.put(file.getId(), file.toInfo());
        }
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    public void delete(String fileId) {
        this.files.delete(this.find(fileId));
    }

    public long maxFileSize() {
        return this.maxFileSize;
    }

    private static String normalizeContentType(String raw, String filename) {
        String type = raw == null ? "" : raw.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (type.isEmpty() || "application/octet-stream".equals(type)) {
            type = guessByExtension(filename);
        }
        return switch (type) {
            case "image/jpg", "image/pjpeg" -> "image/jpeg";
            case "audio/mpeg", "audio/mp3", "audio/x-mp3" -> "audio/mp3";
            case "audio/x-wav", "audio/wave", "audio/x-pn-wav" -> "audio/wav";
            case "audio/m4a" -> "audio/mp4";
            default -> type;
        };
    }

    private static String guessByExtension(String filename) {
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot < 0) {
            return lower.endsWith("dockerfile") || lower.endsWith("gitignore")
                ? "text/plain" : "application/octet-stream";
        }
        String ext = lower.substring(dot + 1);
        return switch (ext) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "bmp" -> "image/bmp";
            case "svg" -> "image/svg+xml";
            case "pdf" -> "application/pdf";
            case "mp3" -> "audio/mp3";
            case "wav" -> "audio/wav";
            case "m4a" -> "audio/mp4";
            case "ogg", "oga" -> "audio/ogg";
            case "aac" -> "audio/aac";
            case "flac" -> "audio/flac";
            case "mp4", "m4v" -> "video/mp4";
            case "mov" -> "video/quicktime";
            case "mkv" -> "video/x-matroska";
            case "webm" -> "video/webm";
            case "json", "jsonl" -> "application/json";
            case "xml" -> "application/xml";
            case "csv" -> "text/csv";
            case "md", "markdown" -> "text/markdown";
            case "html", "htm" -> "text/html";
            case "css" -> "text/css";
            case "txt" -> "text/plain";
            default -> "application/octet-stream";
        };
    }

    private static String sanitizeFilename(String raw) {
        String name = raw == null ? "file" : raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty() || ".".equals(name) || "..".equals(name)) {
            name = "file";
        }
        return name.length() <= 255 ? name : name.substring(name.length() - 255);
    }

    private static List<String> cleanIds(Collection<String> values) {
        if (values == null) {
            return List.of();
        }
        LinkedHashSet<String> ids = new LinkedHashSet<>();
        for (String value : values) {
            if (StringUtils.hasText(value)) {
                ids.add(value.trim());
            }
        }
        return List.copyOf(ids);
    }

    private static void requireFileId(String fileId) {
        if (!StringUtils.hasText(fileId)) {
            throw invalid("fileId 不能为空");
        }
    }

    private static String sha256(byte[] data) {
        try {
            return HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(data));
        } catch (NoSuchAlgorithmException error) {
            throw new IllegalStateException("SHA-256 不可用", error);
        }
    }

    private static ServiceException notFound(String fileId) {
        return new ServiceException(404, "FILE_NOT_FOUND", "文件不存在: " + fileId);
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    public record FileInfo(String id, String name, String contentType, long size,
                           String sha256, Instant createdAt) {
    }
}
