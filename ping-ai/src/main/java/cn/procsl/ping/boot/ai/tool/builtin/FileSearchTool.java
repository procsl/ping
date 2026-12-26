package cn.procsl.ping.boot.ai.tool.builtin;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.tool.Ripgrep;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** 内置文件搜索工具：基于 ripgrep 实现 glob 与 grep。 */
public class FileSearchTool {

    private static final int SEARCH_LIMIT = 100;
    private static final String TRUNCATED_MESSAGE =
        "(Results are truncated. Consider using a more specific path or pattern.)";

    private final ToolWorkspace workspace;
    private final Ripgrep ripgrep;

    public FileSearchTool(ToolWorkspace workspace, Ripgrep ripgrep) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
        this.ripgrep = Objects.requireNonNull(ripgrep, "ripgrep 不能为空");
    }

    @Tool(name = "glob",
        description = "按 glob 模式快速搜索文件路径（如 **/*.java 或 src/**/*.ts），返回按修改时间排序的匹配文件路径，最多 100 条。path 省略时使用工作区根目录。",
        requiresConfirmation = false,
        resultConverter = PlainTextToolResultConverter.class)
    public String glob(
        @ToolParam(description = "要匹配的 glob 模式，例如 **/*.java") String pattern,
        @ToolParam(description = "搜索目录（相对工作区或绝对路径）；省略表示工作区根目录，不要传 undefined/null 字符串", required = false) String path) {
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("pattern 不能为空");
        }
        Path search = resolveSearchPath(path);
        if (!Files.isDirectory(search)) {
            throw new IllegalArgumentException("目录不存在: " + search);
        }
        List<String> args = new ArrayList<>(List.of(
            "--files", "--follow", "--hidden", "--glob=!.git/*", "--glob=" + pattern));
        Ripgrep.RunResult result = ripgrep.run(search, args);
        if (result.exitCode() != 0) {
            if (result.exitCode() == 1) {
                return "No files found";
            }
            throw new IllegalStateException("ripgrep failed: " + result.stderr().trim());
        }
        List<String> outputLines = result.stdout().lines()
            .filter(line -> !line.isEmpty())
            .toList();
        List<FileEntry> files = new ArrayList<>(outputLines.size());
        for (String line : outputLines) {
            Path full = search.resolve(line).normalize();
            if (!full.isAbsolute()) {
                full = full.toAbsolutePath().normalize();
            }
            files.add(new FileEntry(full.toString(), lastModified(full)));
        }
        files.sort(Comparator.comparingLong(FileEntry::modified).reversed()
            .thenComparing(FileEntry::path));
        if (files.isEmpty()) {
            return "No files found";
        }
        boolean truncated = files.size() > SEARCH_LIMIT;
        List<FileEntry> selected = truncated ? files.subList(0, SEARCH_LIMIT) : files;
        List<String> output = new ArrayList<>(selected.size() + 2);
        for (FileEntry file : selected) {
            output.add(file.path());
        }
        if (truncated) {
            output.add("");
            output.add(TRUNCATED_MESSAGE);
        }
        return String.join("\n", output);
    }

    @Tool(name = "grep",
        description = "按正则表达式快速搜索文件内容，返回按修改时间排序的匹配结果，最多 100 条；可用 include 按文件 glob 过滤（如 *.js 或 *.{ts,tsx}）。path 省略时使用工作区根目录。",
        requiresConfirmation = false,
        resultConverter = PlainTextToolResultConverter.class)
    public String grep(
        @ToolParam(description = "要搜索的正则表达式") String pattern,
        @ToolParam(description = "搜索目录或文件（相对工作区或绝对路径）；省略表示工作区根目录", required = false) String path,
        @ToolParam(description = "文件过滤 glob，例如 *.js 或 *.{ts,tsx}", required = false) String include) {
        if (pattern == null || pattern.isBlank()) {
            throw new IllegalArgumentException("pattern 不能为空");
        }
        Path search = resolveSearchPath(path);
        if (!Files.exists(search)) {
            throw new IllegalArgumentException("路径不存在: " + search);
        }
        List<String> args = new ArrayList<>(List.of(
            "-nH", "--field-match-separator=|", "--regexp", pattern));
        if (include != null && !include.isBlank()) {
            args.add("--glob");
            args.add(include);
        }
        args.add(search.toString());
        Ripgrep.RunResult result = ripgrep.run(workspace.root(), args);
        if (result.exitCode() == 1) {
            return "No files found";
        }
        if (result.exitCode() != 0) {
            throw new IllegalStateException("ripgrep failed: " + result.stderr().trim());
        }
        List<GrepEntry> matches = parseMatches(result.stdout());
        if (matches.isEmpty()) {
            return "No files found";
        }
        matches.sort(Comparator.comparingLong(GrepEntry::modified).reversed());
        boolean truncated = matches.size() > SEARCH_LIMIT;
        List<GrepEntry> finalMatches = truncated
            ? matches.subList(0, SEARCH_LIMIT) : matches;
        List<String> output = new ArrayList<>(finalMatches.size() * 2 + 3);
        output.add("Found " + finalMatches.size() + " matches");
        String currentFile = "";
        for (GrepEntry match : finalMatches) {
            if (!currentFile.equals(match.path())) {
                if (!currentFile.isEmpty()) {
                    output.add("");
                }
                currentFile = match.path();
                output.add(currentFile + ":");
            }
            output.add("  Line " + match.lineNumber() + ": " + match.lineText());
        }
        if (truncated) {
            output.add("");
            output.add(TRUNCATED_MESSAGE);
        }
        return String.join("\n", output);
    }

    private List<GrepEntry> parseMatches(String stdout) {
        String trimmed = stdout.trim();
        if (trimmed.isEmpty()) {
            return List.of();
        }
        List<GrepEntry> matches = new ArrayList<>();
        for (String line : trimmed.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\|", -1);
            if (parts.length < 3 || parts[0].isEmpty() || parts[1].isEmpty()) {
                continue;
            }
            int lineNumber;
            try {
                lineNumber = Integer.parseInt(parts[1]);
            } catch (NumberFormatException error) {
                continue;
            }
            String lineText = String.join("|",
                java.util.Arrays.copyOfRange(parts, 2, parts.length));
            Path file = Path.of(parts[0]);
            if (!file.isAbsolute()) {
                file = workspace.root().resolve(file).normalize();
            }
            Long modified = lastModifiedOrNull(file);
            if (modified == null) {
                continue;
            }
            matches.add(new GrepEntry(file.toString(), modified, lineNumber, lineText));
        }
        return matches;
    }

    private Path resolveSearchPath(String path) {
        return path == null || path.isBlank() ? workspace.root() : workspace.resolve(path);
    }

    private static long lastModified(Path file) {
        Long modified = lastModifiedOrNull(file);
        return modified == null ? 0 : modified;
    }

    private static Long lastModifiedOrNull(Path file) {
        try {
            FileTime time = Files.getLastModifiedTime(file);
            return time.toMillis();
        } catch (IOException error) {
            return null;
        }
    }

    private record FileEntry(String path, long modified) {
    }

    private record GrepEntry(String path, long modified, int lineNumber, String lineText) {
    }
}
