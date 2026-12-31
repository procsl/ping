package cn.procsl.ping.boot.file.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Duration;
import java.time.Instant;
import java.util.Locale;

@Getter
@Entity
@Table(name = "file_metadata",
    indexes = @Index(name = "idx_file_metadata_expires_at", columnList = "expires_at"))
@NoArgsConstructor(access = AccessLevel.PROTECTED)
@RepositoryCreator(packageName = "cn.procsl.ping.boot.file.repository")
public class FileMetadata {

    @Id
    @Column(name = "path", length = 512, nullable = false)
    private String path;

    @Column(name = "file_name", length = 255, nullable = false)
    private String fileName;

    @Column(name = "content_type", length = 128, nullable = false)
    private String contentType;

    @Column(name = "size", nullable = false)
    private long size;

    @Column(name = "sha256", length = 64, nullable = false)
    private String sha256;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    private FileMetadata(String path, String fileName, String contentType, long size, String sha256,
                         Instant createdAt, Instant updatedAt, Instant expiresAt) {
        this.path = FilePaths.normalize(path);
        this.fileName = FilePaths.sanitizeFileName(fileName);
        this.contentType = normalizeContentType(contentType, this.fileName);
        if (size < 0) {
            throw new FileException(400, "INVALID_ARGUMENT", "文件大小不能为负数");
        }
        if (sha256 == null || sha256.length() != 64) {
            throw new FileException(400, "INVALID_ARGUMENT", "SHA-256 摘要格式非法");
        }
        this.size = size;
        this.sha256 = sha256;
        this.createdAt = createdAt;
        this.updatedAt = updatedAt;
        this.expiresAt = expiresAt;
    }

    public static FileMetadata uploaded(String path, String fileName, String contentType,
                                        long size, String sha256,
                                        String tempDir, Duration tempTtl, Instant now) {
        String normalizedPath = FilePaths.normalize(path);
        Instant expiry = isInTemp(normalizedPath, tempDir) ? now.plus(tempTtl) : null;
        return new FileMetadata(normalizedPath, fileName, contentType, size, sha256, now, now, expiry);
    }

    public FileMetadata withNewContent(String contentType, long size, String sha256,
                                       String tempDir, Duration tempTtl, Instant now) {
        String cleanName = FilePaths.sanitizeFileName(this.fileName);
        FileMetadata fresh = new FileMetadata(this.path, cleanName, contentType, size, sha256,
            this.createdAt, now, isInTemp(this.path, tempDir) ? now.plus(tempTtl) : null);
        copyFrom(fresh);
        return this;
    }

    public FileMetadata movedTo(String targetPath, String tempDir, Duration tempTtl, Instant now) {
        String normalizedTarget = FilePaths.normalize(targetPath);
        Instant expiry = null;
        if (isInTemp(normalizedTarget, tempDir)) {
            expiry = this.expiresAt != null ? this.expiresAt : now.plus(tempTtl);
        }
        return new FileMetadata(normalizedTarget, this.fileName, this.contentType, this.size, this.sha256,
            this.createdAt, now, expiry);
    }

    public FileMetadata copiedTo(String targetPath, String tempDir, Duration tempTtl, Instant now) {
        String normalizedTarget = FilePaths.normalize(targetPath);
        Instant expiry = isInTemp(normalizedTarget, tempDir) ? now.plus(tempTtl) : null;
        return new FileMetadata(normalizedTarget, this.fileName, this.contentType, this.size, this.sha256,
            now, now, expiry);
    }

    public void verifyContent(long actualSize, String actualSha256) {
        if (this.size != actualSize || !this.sha256.equals(actualSha256)) {
            throw new FileException(500, "FILE_INTEGRITY_ERROR", "文件复制后内容与源不一致");
        }
    }

    public void rescheduleExpiry(Instant expiresAt, Instant now) {
        this.expiresAt = expiresAt;
        this.updatedAt = now;
    }

    public boolean isExpired(Instant now) {
        return this.expiresAt != null && !now.isBefore(this.expiresAt);
    }

    public static String normalizeContentType(String raw, String fileName) {
        String type = raw == null ? "" : raw.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (type.isEmpty() || "application/octet-stream".equals(type)) {
            type = guessByExtension(fileName);
        }
        return switch (type) {
            case "image/jpg", "image/pjpeg" -> "image/jpeg";
            case "audio/mpeg", "audio/mp3", "audio/x-mp3" -> "audio/mp3";
            case "audio/x-wav", "audio/wave", "audio/x-pn-wav" -> "audio/wav";
            case "audio/m4a" -> "audio/mp4";
            default -> type;
        };
    }

    private void copyFrom(FileMetadata source) {
        this.fileName = source.fileName;
        this.contentType = source.contentType;
        this.size = source.size;
        this.sha256 = source.sha256;
        this.createdAt = source.createdAt;
        this.updatedAt = source.updatedAt;
        this.expiresAt = source.expiresAt;
    }

    private static boolean isInTemp(String path, String tempDir) {
        return FilePaths.isWithin(tempDir, path);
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
}
