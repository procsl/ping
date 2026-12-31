package cn.procsl.ping.boot.agent.tool;

import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.util.StringUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

public class ReadTool {

    private static final int DEFAULT_READ_LIMIT = 2000;
    private static final int MAX_PAGE_BYTES = 50 * 1024;
    private static final int MAX_DIR_ENTRIES = 1000;
    private static final int MAX_LINE_LENGTH = 2000;
    private static final long MAX_READ_FILE_BYTES = 20L * 1024 * 1024;
    private static final int BINARY_SNIFF_BYTES = 4096;
    private static final Set<String> BINARY_EXTENSIONS = Set.of(
        ".zip", ".tar", ".gz", ".exe", ".dll", ".so", ".class", ".jar", ".war",
        ".7z", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".odt", ".ods",
        ".odp", ".bin", ".dat", ".obj", ".o", ".a", ".lib", ".wasm", ".pyc", ".pyo");
    private static final List<String> ENV_WHITELIST = List.of(".env.sample", ".example");

    private final Workspace workspace;

    public ReadTool(Workspace workspace) {
        this.workspace = java.util.Objects.requireNonNull(workspace, "workspace 不能为空");
    }

    @Tool(name = "read",
        description = "读取文本文件内容或目录列表。文本带行号前缀返回（行号从 1 显示，分页参数 offset 是从 0 开始的行下标），单页最多 2000 行与 50 KiB；二进制文件不支持读取。",
        requiresConfirmation = false,
        resultConverter = PlainTextToolResultConverter.class)
    public String read(
        @ToolParam(description = "要读取的文件或目录路径（绝对路径或相对工作区根目录）") String path,
        @ToolParam(description = "起始行下标（从 0 开始，如显示行号 00011 对应下标 10），默认 0", required = false) Integer offset,
        @ToolParam(description = "最多读取行数，默认 2000", required = false) Integer limit) {
        String target = StringUtils.hasText(path) ? path.trim() : null;
        if (!StringUtils.hasText(target)) {
            throw new IllegalArgumentException("path 不能为空");
        }
        String rel = this.workspace.relativePath(target);
        if (isBlockedEnv(rel)) {
            throw new IllegalArgumentException("禁止读取敏感环境文件: " + target);
        }
        Workspace.Stat stat = this.workspace.stat(target);
        if (!stat.exists()) {
            throw new IllegalArgumentException(this.notFoundMessage(rel));
        }
        if (stat.directory()) {
            return this.readDirectory(target);
        }
        if (!stat.regularFile()) {
            throw new IllegalArgumentException("不是普通文件: " + target);
        }
        byte[] bytes = this.workspace.readBytes(target, MAX_READ_FILE_BYTES);
        String fileName = fileNameOf(rel);
        if (isBinaryFile(fileName, bytes)) {
            throw new IllegalArgumentException("无法读取二进制文件: " + target);
        }
        int start = offset == null ? 0 : offset;
        int count = limit == null ? DEFAULT_READ_LIMIT : limit;
        if (start < 0) {
            throw new IllegalArgumentException("offset 不能小于 0");
        }
        if (count < 1) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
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

    private String readDirectory(String target) {
        List<Workspace.Entry> entries = this.workspace.list(target).stream()
            .sorted((a, b) -> {
                if (a.directory() != b.directory()) return a.directory() ? -1 : 1;
                return a.name().compareToIgnoreCase(b.name());
            })
            .limit(MAX_DIR_ENTRIES + 1L)
            .toList();
        boolean truncated = entries.size() > MAX_DIR_ENTRIES;
        List<String> names = new ArrayList<>();
        for (Workspace.Entry entry : entries.subList(0, Math.min(entries.size(), MAX_DIR_ENTRIES))) {
            names.add(entry.name() + (entry.directory() ? "/" : ""));
        }
        StringBuilder output = new StringBuilder("<dir>\n");
        output.append(String.join("\n", names));
        output.append("\n\n(").append(names.size()).append(" entries");
        if (truncated) {
            output.append(", 已截断");
        }
        output.append(")\n</dir>");
        return output.toString();
    }

    private String notFoundMessage(String rel) {
        String display = this.workspace.fullPath(rel);
        int slash = rel.lastIndexOf('/');
        String parentRel = slash < 0 ? "" : rel.substring(0, slash);
        String base = fileNameOf(rel).toLowerCase(Locale.ROOT);
        if (base.isBlank()) return "File not found: " + display;
        Set<String> suggestions = new LinkedHashSet<>();
        try {
            this.workspace.list(parentRel).stream()
                .map(Workspace.Entry::name).filter(name -> !name.isBlank())
                .sorted()
                .filter(name -> {
                    String lower = name.toLowerCase(Locale.ROOT);
                    return lower.contains(base) || base.contains(lower);
                })
                .limit(3)
                .map(name -> this.workspace.fullPath(parentRel.isEmpty() ? name : parentRel + "/" + name))
                .forEach(suggestions::add);
        } catch (RuntimeException ignored) {
        }
        if (suggestions.isEmpty()) {
            return "File not found: " + display;
        }
        return "File not found: " + display + "\n\nDid you mean one of these?\n"
            + String.join("\n", suggestions);
    }

    private static String fileNameOf(String rel) {
        int slash = rel.lastIndexOf('/');
        return slash < 0 ? rel : rel.substring(slash + 1);
    }

    static boolean isBlockedEnv(String path) {
        if (path == null || !path.contains(".env")) return false;
        for (String allowed : ENV_WHITELIST) {
            if (path.endsWith(allowed)) return false;
        }
        return true;
    }

    private static boolean isBinaryFile(String name, byte[] bytes) {
        String lower = name.toLowerCase(Locale.ROOT);
        for (String extension : BINARY_EXTENSIONS) {
            if (lower.endsWith(extension)) return true;
        }
        if (bytes.length == 0) return false;
        int read = Math.min(BINARY_SNIFF_BYTES, bytes.length);
        int nonPrintable = 0;
        for (int i = 0; i < read; i++) {
            int value = bytes[i] & 0xFF;
            if (value == 0) return true;
            if (value < 9 || (value > 13 && value < 32)) nonPrintable++;
        }
        return (double) nonPrintable / read > 0.3;
    }
}
