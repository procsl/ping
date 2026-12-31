package cn.procsl.ping.boot.agent.tool;

import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

public class FileSearchTool {

    private static final int SEARCH_LIMIT = 100;
    private static final String TRUNCATED_MESSAGE =
        "(Results are truncated. Consider using a more specific path or pattern.)";

    private final Workspace workspace;

    public FileSearchTool(Workspace workspace) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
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
        Workspace.Stat stat = workspace.stat(path);
        if (!stat.exists() || !stat.directory()) {
            throw new IllegalArgumentException("目录不存在: " + displayFull(path));
        }
        List<Workspace.SearchHit> hits = workspace.search(new Workspace.SearchQuery(false, pattern, path, null));
        List<FileEntry> files = new ArrayList<>(hits.size());
        for (Workspace.SearchHit hit : hits) {
            files.add(new FileEntry(workspace.fullPath(hit.path()), hit.modifiedAt()));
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
        Workspace.Stat stat = workspace.stat(path);
        if (!stat.exists()) {
            throw new IllegalArgumentException("路径不存在: " + displayFull(path));
        }
        List<Workspace.SearchHit> hits = workspace.search(new Workspace.SearchQuery(true, pattern, path, include));
        List<GrepEntry> matches = new ArrayList<>(hits.size());
        for (Workspace.SearchHit hit : hits) {
            matches.add(new GrepEntry(workspace.fullPath(hit.path()), hit.modifiedAt(),
                hit.lineNumber(), hit.lineText()));
        }
        if (matches.isEmpty()) {
            return "No files found";
        }
        matches.sort(Comparator.comparingLong(GrepEntry::modified).reversed());
        boolean truncated = matches.size() > SEARCH_LIMIT;
        List<GrepEntry> finalMatches = truncated ? matches.subList(0, SEARCH_LIMIT) : matches;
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

    private String displayFull(String path) {
        try {
            return workspace.fullPath(workspace.relativePath(path));
        } catch (RuntimeException error) {
            return String.valueOf(path);
        }
    }

    private record FileEntry(String path, long modified) {
    }

    private record GrepEntry(String path, long modified, int lineNumber, String lineText) {
    }
}
