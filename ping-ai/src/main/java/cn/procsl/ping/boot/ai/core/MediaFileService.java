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

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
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
    public static final String MODEL_FILE_IDS_METADATA = "ping.ai.model_file_ids";
    public static final int MAX_FILES_PER_MESSAGE = 10;
    public static final long DEFAULT_MAX_FILE_SIZE = 20L * 1024 * 1024;

    private static final int MAX_IMAGE_DIMENSION = 2000;
    private static final int MAX_IMAGE_BASE64_BYTES = 5 * 1024 * 1024;
    private static final int MAX_TEXT_FILE_CHARS = 100_000;
    private static final int MAX_TEXT_FILE_LINES = 2000;

    private static final Set<String> IMAGE_TYPES = Set.of(
        "image/jpeg", "image/png", "image/webp", "image/gif", "image/bmp");
    private static final Set<String> NATIVE_AUDIO_TYPES = Set.of("audio/mp3", "audio/wav");
    private static final Set<String> EXTRA_AUDIO_TYPES = Set.of(
        "audio/mp4", "audio/ogg", "audio/webm", "audio/aac", "audio/flac", "audio/x-m4a");
    private static final Set<String> VIDEO_TYPES = Set.of(
        "video/mp4", "video/webm", "video/quicktime", "video/x-matroska", "video/x-msvideo");
    private static final Set<String> TEXT_MIME_TYPES = Set.of(
        "application/json", "application/xml", "application/javascript", "application/x-javascript",
        "application/yaml", "application/x-yaml", "application/toml", "application/sql",
        "application/csv", "application/xhtml+xml");
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
        "txt", "md", "markdown", "mdx", "log", "csv", "tsv", "json", "jsonl", "xml",
        "yaml", "yml", "toml", "ini", "cfg", "conf", "properties", "sql", "html", "htm", "css",
        "js", "jsx", "ts", "tsx", "mjs", "cjs", "java", "kt", "py", "rb", "php", "go", "rs",
        "c", "h", "cpp", "hpp", "cs", "swift", "sh", "bash", "zsh", "fish", "bat", "ps1",
        "dockerfile", "gitignore", "vue", "svelte", "gradle", "kts", "svg");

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
        String normalizedType = normalizeContentType(contentType, originalFilename);
        String digest = sha256(data);
        String existingId = findReusableId(digest, normalizedType);
        if (existingId != null) {
            return toInfo(find(existingId));
        }
        AiFile entity = new AiFile();
        entity.setId(UUID.randomUUID().toString());
        entity.setFileName(sanitizeFilename(originalFilename));
        entity.setContentType(normalizedType);
        entity.setSize(data.length);
        entity.setSha256(digest);
        entity.setCreatedAt(Instant.now());
        entity.setData(data);
        files.save(entity);
        return toInfo(entity);
    }

    private String findReusableId(String digest, String contentType) {
        if (entityManager == null) {
            return null;
        }
        List<String> found = entityManager.createQuery(
                "select f.id from AiFile f where f.sha256 = :sha and f.contentType = :type order by f.createdAt desc",
                String.class)
            .setParameter("sha", digest)
            .setParameter("type", contentType)
            .setMaxResults(1)
            .getResultList();
        return found.isEmpty() ? null : found.get(0);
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
        return validateForModel(fileIds, MAX_FILES_PER_MESSAGE);
    }

    public List<String> validateForModel(List<String> fileIds, int maxCount) {
        List<String> ids = cleanIds(fileIds);
        if (ids.size() > maxCount) {
            throw invalid("单条消息最多携带 " + maxCount + " 个附件");
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        List<FileInfo> infos = describe(ids);
        if (infos.size() != ids.size()) {
            Set<String> foundIds = new HashSet<>();
            infos.forEach(info -> foundIds.add(info.id()));
            String missing = ids.stream().filter(id -> !foundIds.contains(id)).findFirst().orElse("");
            throw notFound(missing);
        }
        for (FileInfo info : infos) {
            requireSupportedType(info);
        }
        return ids;
    }

    public ModelPayload toModelPayload(List<String> fileIds, Set<String> modalities) {
        return toModelPayload(fileIds, fileIds, modalities);
    }

    public ModelPayload toModelPayload(List<String> fileIds, List<String> modelFileIds,
                                       Set<String> modalities) {
        List<String> modelIds = cleanIds(modelFileIds);
        if (modelIds.isEmpty()) {
            modelIds = cleanIds(fileIds);
        }
        List<Media> media = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        Set<String> seenIds = new LinkedHashSet<>();
        int derivedImageCount = 0;
        Set<String> originalIds = new HashSet<>(cleanIds(fileIds));
        for (String id : modelIds) {
            if (!seenIds.add(id)) {
                continue;
            }
            AiFile file = find(id);
            String type = file.getContentType();
            if (isTextLike(type, file.getFileName())) {
                notes.add(textAttachmentBlock(file));
            } else if (IMAGE_TYPES.contains(type)) {
                if (modalities == null || modalities.contains("image")) {
                    EncodedMedia encoded = normalizeImageForModel(file);
                    media.add(Media.builder()
                        .id(file.getId())
                        .mimeType(MimeType.valueOf(encoded.contentType()))
                        .name(encoded.fileName())
                        .data(encoded.data())
                        .build());
                    if (!originalIds.contains(id)) {
                        derivedImageCount += 1;
                    }
                } else {
                    notes.add("（图片附件「" + file.getFileName() + "」已上传，但当前模型不支持图片输入，图像数据未发送给模型。）");
                }
            } else if ("application/pdf".equals(type)) {
                if (modalities != null && modalities.contains("pdf")) {
                    media.add(Media.builder()
                        .id(file.getId())
                        .mimeType(MimeType.valueOf("application/pdf"))
                        .name(file.getFileName())
                        .data(file.getData())
                        .build());
                } else {
                    notes.add("（PDF 附件「" + file.getFileName() + "」已上传，但当前模型不支持 PDF 输入，文档数据未发送给模型。）");
                }
            } else if (NATIVE_AUDIO_TYPES.contains(type)) {
                if (modalities != null && modalities.contains("audio")) {
                    media.add(Media.builder()
                        .id(file.getId())
                        .mimeType(MimeType.valueOf(type))
                        .name(file.getFileName())
                        .data(file.getData())
                        .build());
                } else {
                    notes.add("（音频附件「" + file.getFileName() + "」已上传，但当前模型不支持音频输入，音频数据未发送给模型。）");
                }
            } else if (EXTRA_AUDIO_TYPES.contains(type)) {
                notes.add("（音频附件「" + file.getFileName() + "」格式为 " + type
                    + "，当前模型未收到可识别的音频流；请转换为 MP3/WAV 后重试。）");
            } else if (isVideoType(type)) {
                if (derivedImageCount > 0) {
                    notes.add("附件视频「" + file.getFileName()
                        + "」的画面内容见随附的关键帧图像（按时间顺序提取）；视频原文件预览地址：/v1/ai/files/" + file.getId());
                } else {
                    notes.add("附件视频「" + file.getFileName()
                        + "」暂无法直接送入模型解码；可提取画面帧图片后重新发送，或粘贴文件中的文本内容。");
                }
            } else {
                notes.add("（附件「" + file.getFileName() + "」类型 " + type + " 不支持直接注入模型。）");
            }
        }
        return new ModelPayload(List.copyOf(media), List.copyOf(notes));
    }

    public List<Media> toModelMedia(List<String> fileIds) {
        return toModelPayload(fileIds, fileIds, Set.of("image", "audio", "pdf")).media();
    }

    public static List<String> fileIdsOf(Map<String, Object> metadata) {
        return idsFromMetadata(metadata, FILE_IDS_METADATA);
    }

    public static List<String> modelFileIdsOf(Map<String, Object> metadata) {
        List<String> modelIds = idsFromMetadata(metadata, MODEL_FILE_IDS_METADATA);
        return modelIds.isEmpty() ? fileIdsOf(metadata) : modelIds;
    }

    private static List<String> idsFromMetadata(Map<String, Object> metadata, String key) {
        if (metadata == null || !(metadata.get(key) instanceof Collection<?> values)) {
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

    private String textAttachmentBlock(AiFile file) {
        String raw = new String(file.getData(), StandardCharsets.UTF_8);
        String[] lines = raw.split("\n", -1);
        StringBuilder body = new StringBuilder();
        int end = Math.min(lines.length, MAX_TEXT_FILE_LINES);
        for (int i = 0; i < end && body.length() < MAX_TEXT_FILE_CHARS; i++) {
            String line = lines[i].replace("\r", "");
            if (body.length() > 0) {
                body.append('\n');
            }
            body.append(line);
        }
        if (body.length() > MAX_TEXT_FILE_CHARS) {
            body.setLength(MAX_TEXT_FILE_CHARS);
        }
        String safeName = file.getFileName().replace("\"", "'");
        StringBuilder block = new StringBuilder("<attachment name=\"").append(safeName).append("\">\n");
        block.append(body);
        if (lines.length > end || body.length() >= MAX_TEXT_FILE_CHARS) {
            block.append("\n...(内容已截断)");
        }
        block.append("\n</attachment>");
        return block.toString();
    }

    private static EncodedMedia normalizeImageForModel(AiFile file) {
        byte[] original = file.getData();
        String type = file.getContentType();
        if ("image/webp".equals(type)) {
            return new EncodedMedia(type, file.getFileName(), original);
        }
        if ("image/bmp".equals(type)) {
            EncodedMedia converted = reencodePngOriginalSize(original, file.getFileName(), type);
            return converted != null ? converted : new EncodedMedia(type, file.getFileName(), original);
        }
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(original));
            if (image == null) {
                return new EncodedMedia(type, file.getFileName(), original);
            }
            int w = image.getWidth();
            int h = image.getHeight();
            boolean oversized = w > MAX_IMAGE_DIMENSION || h > MAX_IMAGE_DIMENSION
                || base64Size(original) > MAX_IMAGE_BASE64_BYTES;
            if (!oversized) {
                return new EncodedMedia(type, file.getFileName(), original);
            }
            double scale = Math.min(1.0, Math.min(
                (double) MAX_IMAGE_DIMENSION / w, (double) MAX_IMAGE_DIMENSION / h));
            int nw = Math.max(1, (int) Math.round(w * scale));
            int nh = Math.max(1, (int) Math.round(h * scale));
            BufferedImage scaled = new BufferedImage(nw, nh,
                "image/jpeg".equals(type) ? BufferedImage.TYPE_INT_RGB : BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = scaled.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.drawImage(image, 0, 0, nw, nh, null);
            g.dispose();

            String targetType = "image/jpeg".equals(type) ? "image/jpeg" : "image/png";
            byte[] encoded = writeImage(scaled, targetType);
            if (targetType.equals("image/png") && encoded != null
                && base64Size(encoded) > MAX_IMAGE_BASE64_BYTES) {
                BufferedImage rgb = new BufferedImage(nw, nh, BufferedImage.TYPE_INT_RGB);
                Graphics2D g2 = rgb.createGraphics();
                g2.drawImage(scaled, 0, 0, null);
                g2.dispose();
                byte[] jpeg = writeJpeg(rgb, 0.85f);
                if (jpeg != null) {
                    targetType = "image/jpeg";
                    encoded = jpeg;
                }
            }
            if (encoded == null) {
                return new EncodedMedia(type, file.getFileName(), original);
            }
            String ext = "image/jpeg".equals(targetType) ? ".jpg" : ".png";
            return new EncodedMedia(targetType, file.getFileName() + ext, encoded);
        } catch (Exception error) {
            return new EncodedMedia(type, file.getFileName(), original);
        }
    }

    private static EncodedMedia reencodePngOriginalSize(byte[] data, String name, String fallbackType) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(data));
            if (image == null) {
                return null;
            }
            byte[] png = writeImage(image, "image/png");
            return png == null ? null : new EncodedMedia("image/png", name + ".png", png);
        } catch (Exception error) {
            return new EncodedMedia(fallbackType, name, data);
        }
    }

    private static byte[] writeImage(BufferedImage image, String mimeType) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        String format = mimeType.equals("image/jpeg") ? "jpeg" : "png";
        ImageWriter writer = ImageIO.getImageWritersByFormatName(format).next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            writer.write(new IIOImage(image, null, null));
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static byte[] writeJpeg(BufferedImage image, float quality) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
        try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(quality);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return out.toByteArray();
    }

    private static long base64Size(byte[] bytes) {
        return (bytes.length + 2L) / 3L * 4L;
    }

    private static boolean isTextLike(String contentType, String filename) {
        String type = contentType == null ? "" : contentType.toLowerCase(Locale.ROOT);
        if (type.startsWith("text/") || TEXT_MIME_TYPES.contains(type)
            || "image/svg+xml".equals(type)) {
            return true;
        }
        String lower = filename == null ? "" : filename.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot >= 0 && TEXT_EXTENSIONS.contains(lower.substring(dot + 1))) {
            return true;
        }
        return lower.endsWith("dockerfile") || lower.endsWith("gitignore");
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

    private static void requireSupportedType(FileInfo info) {
        String type = info.contentType();
        if (IMAGE_TYPES.contains(type) || NATIVE_AUDIO_TYPES.contains(type)
            || EXTRA_AUDIO_TYPES.contains(type) || VIDEO_TYPES.contains(type)
            || "application/pdf".equals(type) || isTextLike(type, info.name())) {
            return;
        }
        throw new ServiceException(415, "UNSUPPORTED_MEDIA_TYPE",
            "模型不支持该文件类型: " + type + "（支持图片、常见音频与视频、PDF 以及文本/代码文件）");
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
            default -> TEXT_EXTENSIONS.contains(ext) ? "text/plain" : "application/octet-stream";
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

    public static boolean isVideoType(String contentType) {
        return contentType != null && contentType.startsWith("video/");
    }

    public record ModelPayload(List<Media> media, List<String> notes) {
    }

    private record EncodedMedia(String contentType, String fileName, byte[] data) {
    }

    public record FileInfo(String id, String name, String contentType, long size,
                           String sha256, Instant createdAt) {
    }
}
