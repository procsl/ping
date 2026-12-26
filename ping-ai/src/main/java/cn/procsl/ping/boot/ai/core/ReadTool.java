package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.domain.AiFile;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.util.StringUtils;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/** 内置文件读取工具，按 OpenCode 的读取约定返回行号文本、目录列表与多模态媒体引用。 */
public class ReadTool {

    private static final int DEFAULT_READ_LIMIT = 2000;
    private static final int MAX_PAGE_BYTES = 50 * 1024;
    private static final int MAX_DIR_ENTRIES = 1000;
    private static final int MAX_LINE_LENGTH = 2000;
    private static final long MAX_MEDIA_FILE_BYTES = 20L * 1024 * 1024;
    private static final int BINARY_SNIFF_BYTES = 4096;
    private static final Set<String> BINARY_EXTENSIONS = Set.of(
        ".zip", ".tar", ".gz", ".exe", ".dll", ".so", ".class", ".jar", ".war",
        ".7z", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".odt", ".ods",
        ".odp", ".bin", ".dat", ".obj", ".o", ".a", ".lib", ".wasm", ".pyc", ".pyo");
    private static final List<String> ENV_WHITELIST = List.of(".env.sample", ".example");
    private static final Map<String, String> MEDIA_EXTENSIONS = Map.ofEntries(
        Map.entry("png", "image/png"), Map.entry("jpg", "image/jpeg"),
        Map.entry("jpeg", "image/jpeg"), Map.entry("webp", "image/webp"),
        Map.entry("gif", "image/gif"), Map.entry("bmp", "image/bmp"),
        Map.entry("pdf", "application/pdf"),
        Map.entry("mp3", "audio/mp3"), Map.entry("wav", "audio/wav"),
        Map.entry("m4a", "audio/mp4"), Map.entry("ogg", "audio/ogg"),
        Map.entry("aac", "audio/aac"), Map.entry("flac", "audio/flac"),
        Map.entry("mp4", "video/mp4"), Map.entry("webm", "video/webm"),
        Map.entry("mov", "video/quicktime"), Map.entry("mkv", "video/x-matroska"));

    private final ToolWorkspace workspace;
    private final MediaFileService mediaFiles;

    public ReadTool(ToolWorkspace workspace) {
        this(workspace, null);
    }

    public ReadTool(ToolWorkspace workspace, MediaFileService mediaFiles) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
        this.mediaFiles = mediaFiles;
    }

    public String read(String path, Integer offset, Integer limit) {
        return read(path, null, offset, limit);
    }

    public String read(String path, String filePath, Integer offset, Integer limit) {
        return read(path, filePath, null, offset, limit);
    }

    @Tool(name = "read",
        description = "读取文件内容、目录列表或多模态文件（图片/PDF/音频）。path 传文件或目录路径（绝对路径或相对工作区根目录）或附件地址 /v1/ai/files/{fileId}；也可用 file_id 直接读取用户上传的附件；文本按行号返回，单页最多 2000 行与 50 KiB；图片、PDF 和 MP3/WAV 音频会作为媒体内容提供给模型。",
        requiresConfirmation = false,
        resultConverter = PlainTextToolResultConverter.class)
    public String read(
        @ToolParam(description = "要读取的文件或目录路径（绝对路径或相对工作区根目录），或附件地址 /v1/ai/files/{fileId}", required = false) String path,
        @ToolParam(description = "兼容参数：文件路径别名，优先使用 path", required = false) String filePath,
        @ToolParam(description = "已上传附件的 file_id（用户附件索引中的 file_id），传此参数时直接读取对应附件", required = false) String file_id,
        @ToolParam(description = "起始行号（从 0 开始），默认 0", required = false) Integer offset,
        @ToolParam(description = "最多读取行数，默认 2000", required = false) Integer limit) {
        String fromUrl = fileIdFromUrl(path);
        if (StringUtils.hasText(file_id) || fromUrl != null) {
            return readStoredFile(StringUtils.hasText(file_id) ? file_id.trim() : fromUrl);
        }
        String target = StringUtils.hasText(path) ? path.trim() : filePath;
        if (!StringUtils.hasText(target)) {
            throw new IllegalArgumentException("path 不能为空");
        }
        Path file = workspace.resolve(target);
        if (isBlockedEnv(file)) {
            throw new IllegalArgumentException("禁止读取敏感环境文件: " + file);
        }
        if (!Files.exists(file)) {
            throw new IllegalArgumentException(notFoundMessage(file));
        }
        if (Files.isDirectory(file)) {
            return readDirectory(file);
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("不是普通文件: " + file);
        }
        long size = fileSize(file);
        String fileName = file.getFileName() == null ? file.toString() : file.getFileName().toString();
        String mediaType = MEDIA_EXTENSIONS.get(extensionOf(fileName));
        long maxFileBytes = mediaFiles != null ? mediaFiles.maxFileSize() : MAX_MEDIA_FILE_BYTES;
        if (mediaType != null) {
            if (size > maxFileBytes) {
                throw new IllegalArgumentException("媒体文件过大（最大 " + (maxFileBytes / 1024 / 1024) + "MB）: " + file);
            }
            byte[] bytes = readBytes(file);
            if (mediaType.startsWith("image/") && !hasImageMagic(bytes)) {
                mediaType = null;
            } else {
                return readMedia(file, fileName, mediaType, bytes);
            }
        }
        if (size > maxFileBytes) {
            throw new IllegalArgumentException("文件过大（最大 " + (maxFileBytes / 1024 / 1024) + "MB），请使用 shell 工具分段读取: " + file);
        }
        if (isBinaryFile(file, size)) {
            throw new IllegalArgumentException("无法读取二进制文件: " + file);
        }
        int start = offset == null ? 0 : offset;
        int count = limit == null ? DEFAULT_READ_LIMIT : limit;
        if (start < 0) {
            throw new IllegalArgumentException("offset 不能小于 0");
        }
        if (count < 1) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        String text = readText(file);
        String[] lines = text.split("\n", -1);
        int maxEnd = (int) Math.min((long) start + count, lines.length);
        List<String> content = new ArrayList<>();
        int usedBytes = 0;
        int index = start;
        for (; index < maxEnd; index++) {
            String line = lines[index].replace("\r", "");
            if (line.length() > MAX_LINE_LENGTH) {
                line = line.substring(0, MAX_LINE_LENGTH) + "...";
            }
            String numbered = String.format("%05d| %s", index + 1, line);
            int lineBytes = numbered.getBytes(StandardCharsets.UTF_8).length + 1;
            if (content.isEmpty() && lineBytes > MAX_PAGE_BYTES) {
                int limitChars = Math.min(line.length(), MAX_PAGE_BYTES / 3);
                String truncated = line.substring(0, limitChars);
                while (String.format("%05d| %s", index + 1, truncated + "...")
                    .getBytes(StandardCharsets.UTF_8).length > MAX_PAGE_BYTES && !truncated.isEmpty()) {
                    truncated = truncated.substring(0, truncated.length() - 16);
                }
                content.add(String.format("%05d| %s", index + 1, truncated) + "...");
                index += 1;
                break;
            }
            if (usedBytes + lineBytes > MAX_PAGE_BYTES) {
                break;
            }
            content.add(numbered);
            usedBytes += lineBytes;
        }
        StringBuilder output = new StringBuilder("<file>\n");
        output.append(String.join("\n", content));
        int lastReadLine = start + content.size();
        if (index < lines.length) {
            output.append("\n\n(File has more lines. Use 'offset' parameter to read beyond line ")
                .append(lastReadLine).append(')');
        } else {
            output.append("\n\n(End of file - total ").append(lines.length).append(" lines)");
        }
        output.append("\n</file>");
        return output.toString();
    }

    private String readDirectory(Path dir) {
        List<String> entries = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> sorted = stream
                .sorted((a, b) -> {
                    boolean aDir = Files.isDirectory(a);
                    boolean bDir = Files.isDirectory(b);
                    if (aDir != bDir) {
                        return aDir ? -1 : 1;
                    }
                    return a.getFileName().toString()
                        .compareToIgnoreCase(b.getFileName().toString());
                })
                .limit(MAX_DIR_ENTRIES + 1L)
                .toList();
            for (Path item : sorted) {
                String name = item.getFileName().toString();
                entries.add(name + (Files.isDirectory(item) ? "/" : ""));
            }
        } catch (IOException error) {
            throw new IllegalArgumentException("读取目录失败: " + error.getMessage());
        }
        boolean truncated = entries.size() > MAX_DIR_ENTRIES;
        if (truncated) {
            entries = entries.subList(0, MAX_DIR_ENTRIES);
        }
        StringBuilder output = new StringBuilder("<dir>\n");
        output.append(String.join("\n", entries));
        output.append("\n\n(").append(entries.size()).append(" entries");
        if (truncated) {
            output.append(", 已截断");
        }
        output.append(")\n</dir>");
        return output.toString();
    }

    private String readMedia(Path file, String fileName, String contentType, byte[] bytes) {
        if (mediaFiles == null) {
            throw new IllegalArgumentException("当前未配置媒体存储，无法读取媒体文件: " + file);
        }
        MediaFileService.FileInfo info = mediaFiles.store(fileName, contentType, bytes);
        return mediaBlock(info.id(), fileName, contentType, bytes, info.size());
    }

    private String readStoredFile(String id) {
        if (mediaFiles == null) {
            throw new IllegalArgumentException("当前未配置媒体存储，无法按 file_id 读取附件: " + id);
        }
        AiFile file = mediaFiles.find(id);
        byte[] bytes = file.getData();
        long size = bytes == null ? 0 : bytes.length;
        if (size == 0) {
            throw new IllegalArgumentException("附件内容为空: " + id);
        }
        if (size > mediaFiles.maxFileSize()) {
            throw new IllegalArgumentException("附件过大（最大 " + (mediaFiles.maxFileSize() / 1024 / 1024) + "MB）: " + id);
        }
        String contentType = file.getContentType();
        boolean image = contentType != null && contentType.startsWith("image/") && hasImageMagic(bytes);
        boolean documentOrAudio = "application/pdf".equals(contentType)
            || "audio/mp3".equals(contentType) || "audio/wav".equals(contentType);
        if (!image && !documentOrAudio) {
            throw new IllegalArgumentException("附件类型不支持直接媒体读取: " + contentType);
        }
        String fileName = file.getFileName() == null || file.getFileName().isBlank()
            ? file.getId() : file.getFileName();
        return mediaBlock(file.getId(), fileName, contentType, bytes, size);
    }

    private static String fileIdFromUrl(String path) {
        if (path == null) {
            return null;
        }
        String value = path.trim();
        String prefix = "/v1/ai/files/";
        if (!value.startsWith(prefix)) {
            return null;
        }
        String rest = value.substring(prefix.length());
        int end = rest.length();
        int query = rest.indexOf('?');
        if (query >= 0) end = query;
        int slash = rest.indexOf('/');
        if (slash >= 0 && slash < end) end = slash;
        String id = rest.substring(0, end).trim();
        return id.isEmpty() ? null : id;
    }

    private static String mediaBlock(String fileId, String fileName, String contentType,
                                     byte[] bytes, long size) {
        String url = "/v1/ai/files/" + fileId;
        String tag = "<media file_id=\"" + xmlAttr(fileId) + "\" name=\"" + xmlAttr(fileName)
            + "\" content_type=\"" + xmlAttr(contentType) + "\" url=\"" + xmlAttr(url) + "\"/>";
        String message;
        if (contentType.startsWith("image/")) {
            String dims = imageDimensions(bytes);
            message = "已读取图片 " + fileName + (dims.isEmpty() ? "" : "（" + dims + "）")
                + "，图像内容将随工具结果提供给模型。";
        } else if ("application/pdf".equals(contentType)) {
            message = "已读取 PDF " + fileName + "（" + size + " 字节），文档内容将提供给支持 PDF 输入的模型。";
        } else if ("audio/mp3".equals(contentType) || "audio/wav".equals(contentType)) {
            message = "已读取音频 " + fileName + "（" + contentType + "），音频内容将提供给支持音频输入的模型。";
        } else {
            message = "已保存媒体文件 " + fileName + "（" + contentType + "，预览地址 " + url + "）。";
        }
        return tag + "\n" + message;
    }

    private static String imageDimensions(byte[] bytes) {
        try {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(bytes));
            if (image != null) {
                return image.getWidth() + "×" + image.getHeight();
            }
        } catch (Exception ignored) {
        }
        return "";
    }

    private static boolean hasImageMagic(byte[] bytes) {
        if (bytes.length < 4) {
            return false;
        }
        if ((bytes[0] & 0xFF) == 0x89 && bytes[1] == 'P' && bytes[2] == 'N' && bytes[3] == 'G') {
            return true;
        }
        if ((bytes[0] & 0xFF) == 0xFF && (bytes[1] & 0xFF) == 0xD8) {
            return true;
        }
        if (bytes[0] == 'G' && bytes[1] == 'I' && bytes[2] == 'F') {
            return true;
        }
        if (bytes[0] == 'B' && bytes[1] == 'M') {
            return true;
        }
        return bytes.length >= 12 && bytes[0] == 'R' && bytes[1] == 'I'
            && bytes[8] == 'W' && bytes[9] == 'E' && bytes[10] == 'B' && bytes[11] == 'P';
    }

    private static String extensionOf(String name) {
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private static String xmlAttr(String raw) {
        return raw.replace("&", "&amp;").replace("\"", "&quot;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private static boolean isBlockedEnv(Path file) {
        String path = file.toString();
        if (!path.contains(".env")) {
            return false;
        }
        for (String allowed : ENV_WHITELIST) {
            if (path.endsWith(allowed)) {
                return false;
            }
        }
        return true;
    }

    private String notFoundMessage(Path file) {
        Path parent = file.getParent();
        String base = file.getFileName() == null ? "" : file.getFileName().toString();
        if (parent == null || base.isBlank() || !Files.isDirectory(parent)) {
            return "File not found: " + file;
        }
        Set<String> suggestions = new LinkedHashSet<>();
        String lowerBase = base.toLowerCase(Locale.ROOT);
        try (Stream<Path> entries = Files.list(parent)) {
            entries.sorted()
                .map(item -> item.getFileName() == null ? "" : item.getFileName().toString())
                .filter(name -> !name.isBlank())
                .filter(name -> {
                    String lower = name.toLowerCase(Locale.ROOT);
                    return lower.contains(lowerBase) || lowerBase.contains(lower);
                })
                .limit(3)
                .forEach(name -> suggestions.add(parent.resolve(name).toString()));
        } catch (IOException ignored) {
        }
        if (suggestions.isEmpty()) {
            return "File not found: " + file;
        }
        return "File not found: " + file + "\n\nDid you mean one of these?\n"
            + String.join("\n", suggestions);
    }

    private static long fileSize(Path file) {
        try {
            return Files.size(file);
        } catch (IOException error) {
            throw new IllegalArgumentException("读取文件信息失败: " + error.getMessage());
        }
    }

    private static byte[] readBytes(Path file) {
        try {
            return Files.readAllBytes(file);
        } catch (IOException error) {
            throw new IllegalArgumentException("读取文件失败: " + error.getMessage());
        }
    }

    private static String readText(Path file) {
        try {
            return Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException error) {
            throw new IllegalArgumentException("读取文件失败: " + error.getMessage());
        }
    }

    private static boolean isBinaryFile(Path file, long size) {
        String name = file.getFileName() == null ? "" : file.getFileName().toString().toLowerCase(Locale.ROOT);
        for (String extension : BINARY_EXTENSIONS) {
            if (name.endsWith(extension)) {
                return true;
            }
        }
        if (size == 0) {
            return false;
        }
        byte[] buffer = new byte[(int) Math.min(BINARY_SNIFF_BYTES, size)];
        int read;
        try (InputStream input = Files.newInputStream(file)) {
            read = input.read(buffer);
        } catch (IOException error) {
            throw new IllegalArgumentException("读取文件失败: " + error.getMessage());
        }
        if (read <= 0) {
            return false;
        }
        int nonPrintable = 0;
        for (int index = 0; index < read; index++) {
            int value = buffer[index] & 0xFF;
            if (value == 0) {
                return true;
            }
            if (value < 9 || (value > 13 && value < 32)) {
                nonPrintable++;
            }
        }
        return (double) nonPrintable / read > 0.3;
    }
}
