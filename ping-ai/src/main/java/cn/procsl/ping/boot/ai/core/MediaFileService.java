package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.domain.AiFile;
import cn.procsl.ping.boot.ai.domain.SessionEvent;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.ai.content.Media;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.util.MimeType;
import org.springframework.util.StringUtils;
import org.springframework.util.unit.DataSize;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 文件存储与模型媒体转换：文件表存二进制，会话消息只存 file_ids 引用。 */
@Service
@Transactional
public class MediaFileService {

    public static final String FILE_IDS_METADATA = "ping.ai.file_ids";
    public static final int MAX_FILES_PER_MESSAGE = 10;
    public static final long DEFAULT_MAX_FILE_SIZE = 20L * 1024 * 1024;

    private static final Set<String> MODEL_CONTENT_TYPES = Set.of(
        "image/jpeg", "image/png", "image/webp", "image/gif",
        "audio/mp3", "audio/wav", "application/pdf");

    private final JpaRepository<AiFile, String> files;
    private final long maxFileSize;

    @PersistenceContext
    private EntityManager entityManager;

    @Autowired
    public MediaFileService(JpaRepository<AiFile, String> files,
                            @Value("${ping.ai.file.max-size:20MB}") DataSize maxFileSize) {
        this(files, maxFileSize.toBytes());
    }

    public MediaFileService(JpaRepository<AiFile, String> files, long maxFileSize) {
        this.files = Objects.requireNonNull(files, "files 不能为空");
        this.maxFileSize = maxFileSize > 0 ? maxFileSize : DEFAULT_MAX_FILE_SIZE;
    }

    public FileInfo store(String originalFilename, String contentType, byte[] data) {
        if (data == null || data.length == 0) {
            throw invalid("文件内容不能为空");
        }
        if (data.length > maxFileSize) {
            throw new ServiceException(413, "FILE_TOO_LARGE",
                "文件超过大小限制: " + (maxFileSize / 1024) + " KB");
        }
        AiFile entity = new AiFile();
        entity.setId(UUID.randomUUID().toString());
        entity.setFileName(sanitizeFilename(originalFilename));
        entity.setContentType(normalizeContentType(contentType, entity.getFileName()));
        entity.setSize(data.length);
        entity.setSha256(sha256(data));
        entity.setCreatedAt(Instant.now());
        entity.setData(data);
        files.save(entity);
        return toInfo(entity);
    }

    @Transactional(readOnly = true)
    public AiFile find(String fileId) {
        requireFileId(fileId);
        return files.findById(fileId)
            .orElseThrow(() -> notFound(fileId));
    }

    @Transactional(readOnly = true)
    public FileInfo metadata(String fileId) {
        return toInfo(find(fileId));
    }

    @Transactional(readOnly = true)
    public List<FileInfo> describe(Collection<String> fileIds) {
        List<String> ids = cleanIds(fileIds);
        if (ids.isEmpty()) {
            return List.of();
        }
        List<FileInfo> found = new ArrayList<>();
        if (entityManager != null) {
            List<Object[]> rows = entityManager.createQuery(
                    "select f.id, f.fileName, f.contentType, f.size, f.sha256, f.createdAt "
                        + "from AiFile f where f.id in :ids", Object[].class)
                .setParameter("ids", ids)
                .getResultList();
            for (Object[] row : rows) {
                found.add(new FileInfo((String) row[0], (String) row[1], (String) row[2],
                    ((Number) row[3]).longValue(), (String) row[4], (Instant) row[5]));
            }
        } else {
            for (AiFile file : files.findAllById(ids)) {
                found.add(toInfo(file));
            }
        }
        Map<String, FileInfo> byId = new HashMap<>();
        for (FileInfo info : found) {
            byId.put(info.id(), info);
        }
        return ids.stream().map(byId::get).filter(Objects::nonNull).toList();
    }

    public void delete(String fileId) {
        AiFile entity = find(fileId);
        if (isReferenced(fileId)) {
            throw new ServiceException(409, "FILE_IN_USE", "文件已被会话引用，不能删除: " + fileId);
        }
        files.delete(entity);
    }

    public List<String> validateForModel(List<String> fileIds) {
        List<String> ids = cleanIds(fileIds);
        if (ids.size() > MAX_FILES_PER_MESSAGE) {
            throw invalid("单条消息最多携带 " + MAX_FILES_PER_MESSAGE + " 个附件");
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        List<FileInfo> infos = describe(ids);
        if (infos.size() != ids.size()) {
            Set<String> foundIds = new LinkedHashSet<>();
            infos.forEach(info -> foundIds.add(info.id()));
            String missing = ids.stream().filter(id -> !foundIds.contains(id)).findFirst().orElse("");
            throw notFound(missing);
        }
        for (FileInfo info : infos) {
            requireModelType(info.contentType());
        }
        return ids;
    }

    public List<Media> toModelMedia(List<String> fileIds) {
        List<String> ids = validateForModel(fileIds);
        List<Media> media = new ArrayList<>(ids.size());
        for (String id : ids) {
            AiFile file = find(id);
            MimeType mimeType = MimeType.valueOf(file.getContentType());
            media.add(Media.builder()
                .id(file.getId())
                .mimeType(mimeType)
                .name(neutralMediaName(file))
                .data(file.getData())
                .build());
        }
        return media;
    }

    public static List<String> fileIdsOf(Map<String, Object> metadata) {
        if (metadata == null || !(metadata.get(FILE_IDS_METADATA) instanceof Collection<?> values)) {
            return List.of();
        }
        List<String> ids = new ArrayList<>();
        for (Object value : values) {
            if (value != null && StringUtils.hasText(value.toString())) {
                ids.add(value.toString());
            }
        }
        return List.copyOf(ids);
    }

    private boolean isReferenced(String fileId) {
        if (entityManager == null) {
            return false;
        }
        Long count = entityManager.createQuery(
                "select count(e) from SessionEvent e where e.eventJson like :pattern", Long.class)
            .setParameter("pattern", "%" + fileId + "%")
            .getSingleResult();
        return count != null && count > 0;
    }

    private static void requireModelType(String contentType) {
        if (!MODEL_CONTENT_TYPES.contains(contentType)) {
            throw new ServiceException(415, "UNSUPPORTED_MEDIA_TYPE",
                "模型不支持该文件类型: " + contentType + "（支持 JPG/PNG/WebP/GIF 图片、MP3/WAV 音频与 PDF）");
        }
    }

    private static String normalizeContentType(String raw, String filename) {
        String type = raw == null ? "" : raw.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        if (type.isEmpty() || "application/octet-stream".equals(type)) {
            type = guessByExtension(filename);
        }
        return switch (type) {
            case "image/jpg" -> "image/jpeg";
            case "audio/mpeg", "audio/mp3" -> "audio/mp3";
            case "audio/x-wav", "audio/wave" -> "audio/wav";
            default -> type;
        };
    }

    private static String guessByExtension(String filename) {
        int dot = filename.lastIndexOf('.');
        if (dot < 0) {
            return "application/octet-stream";
        }
        String ext = filename.substring(dot + 1).toLowerCase(Locale.ROOT);
        return switch (ext) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "pdf" -> "application/pdf";
            case "mp3" -> "audio/mp3";
            case "wav" -> "audio/wav";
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

    private static String neutralMediaName(AiFile file) {
        String shortId = file.getId().substring(0, Math.min(8, file.getId().length()));
        String ext = switch (file.getContentType()) {
            case "image/jpeg" -> ".jpg";
            case "image/png" -> ".png";
            case "image/webp" -> ".webp";
            case "image/gif" -> ".gif";
            case "audio/mp3" -> ".mp3";
            case "audio/wav" -> ".wav";
            case "application/pdf" -> ".pdf";
            default -> "";
        };
        return "file-" + shortId + ext;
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

    private static FileInfo toInfo(AiFile file) {
        return new FileInfo(file.getId(), file.getFileName(), file.getContentType(),
            file.getSize(), file.getSha256(), file.getCreatedAt());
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

