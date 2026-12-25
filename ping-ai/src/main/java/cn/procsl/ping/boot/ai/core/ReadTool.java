package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;

/** 内置文件读取工具，按 OpenCode 的读取约定返回带行号内容。 */
public class ReadTool {

    private static final int DEFAULT_READ_LIMIT = 2000;
    private static final int MAX_LINE_LENGTH = 2000;
    private static final long MAX_FILE_BYTES = 10L * 1024 * 1024;
    private static final int BINARY_SNIFF_BYTES = 4096;
    private static final Set<String> BINARY_EXTENSIONS = Set.of(
        ".zip", ".tar", ".gz", ".exe", ".dll", ".so", ".class", ".jar", ".war",
        ".7z", ".doc", ".docx", ".xls", ".xlsx", ".ppt", ".pptx", ".odt", ".ods",
        ".odp", ".bin", ".dat", ".obj", ".o", ".a", ".lib", ".wasm", ".pyc", ".pyo");
    private static final List<String> ENV_WHITELIST = List.of(".env.sample", ".example");

    private final ToolWorkspace workspace;

    public ReadTool(ToolWorkspace workspace) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
    }

    @Tool(name = "read",
        description = "读取本地文件内容并按 cat -n 风格返回行号。filePath 建议使用绝对路径，相对路径基于工作区根目录；默认从开头读取 2000 行，可用 0-based offset 与 limit 分段读取；单行超过 2000 字符会截断；二进制文件不可读取。",
        requiresConfirmation = false,
        resultConverter = PlainTextToolResultConverter.class)
    public String read(
        @ToolParam(description = "要读取的文件路径，建议绝对路径，相对路径基于工作区根目录") String filePath,
        @ToolParam(description = "起始行号（从 0 开始），默认 0", required = false) Integer offset,
        @ToolParam(description = "最多读取行数，默认 2000", required = false) Integer limit) {
        Path file = workspace.resolve(filePath);
        if (isBlockedEnv(file)) {
            throw new IllegalArgumentException("禁止读取敏感环境文件: " + file);
        }
        if (!Files.exists(file)) {
            throw new IllegalArgumentException(notFoundMessage(file));
        }
        if (!Files.isRegularFile(file)) {
            throw new IllegalArgumentException("不是普通文件: " + file);
        }
        long size = fileSize(file);
        if (size > MAX_FILE_BYTES) {
            throw new IllegalArgumentException("文件过大（最大 10MB），请使用 shell 工具分段读取: " + file);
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
        int end = (int) Math.min((long) start + count, lines.length);
        List<String> content = new ArrayList<>();
        for (int index = start; index < end; index++) {
            String line = lines[index];
            if (line.length() > MAX_LINE_LENGTH) {
                line = line.substring(0, MAX_LINE_LENGTH) + "...";
            }
            content.add(String.format("%05d| %s", index + 1, line));
        }
        StringBuilder output = new StringBuilder("<file>\n");
        output.append(String.join("\n", content));
        int lastReadLine = start + content.size();
        if (lines.length > lastReadLine) {
            output.append("\n\n(File has more lines. Use 'offset' parameter to read beyond line ")
                .append(lastReadLine).append(')');
        } else {
            output.append("\n\n(End of file - total ").append(lines.length).append(" lines)");
        }
        output.append("\n</file>");
        return output.toString();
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
