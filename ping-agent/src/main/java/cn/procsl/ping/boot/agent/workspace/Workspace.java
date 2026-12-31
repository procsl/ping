package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

public final class Workspace {

    private static final long DEFAULT_TEXT_LIMIT = 20L * 1024 * 1024;
    private static final long MAX_GREP_FILE_BYTES = 5L * 1024 * 1024;
    private static final int MAX_WALK_ENTRIES = 20_000;
    private static final int MAX_WALK_DEPTH = 32;
    private static final int MAX_SEARCH_HITS = 50_000;

    private final String id;
    private final String name;
    private final String type;
    private final String projectKey;
    private final String displayRoot;
    private final Backend backend;
    private final WorkspacePaths paths;

    Workspace(String id, String name, String type, String projectKey, String displayRoot,
              Backend backend, WorkspacePaths paths) {
        this.id = Objects.requireNonNull(id, "id 不能为空");
        this.name = Objects.requireNonNull(name, "name 不能为空");
        this.type = Objects.requireNonNull(type, "type 不能为空");
        this.projectKey = Objects.requireNonNull(projectKey, "projectKey 不能为空");
        this.displayRoot = Objects.requireNonNull(displayRoot, "displayRoot 不能为空");
        this.backend = Objects.requireNonNull(backend, "backend 不能为空");
        this.paths = Objects.requireNonNull(paths, "paths 不能为空");
    }

    public static Workspace local(Path root) {
        WorkspacePaths paths = WorkspacePaths.local(root);
        return new Workspace("local:" + paths.full(""), paths.displayRoot(), "local",
            paths.full(""), paths.displayRoot(), new LocalBackend(paths.rootPath(), new Ripgrep("")), paths);
    }

    public String id() {
        return id;
    }

    public String name() {
        return name;
    }

    public String type() {
        return type;
    }

    public String projectKey() {
        return projectKey;
    }

    public String displayRoot() {
        return displayRoot;
    }

    public Stat stat(String path) {
        return backend.stat(relative(path));
    }

    public List<Entry> list(String path) {
        return backend.list(relative(path));
    }

    public byte[] readBytes(String path, long maxBytes) {
        if (maxBytes < 1) {
            throw new IllegalArgumentException("maxBytes 必须大于 0");
        }
        return backend.read(requireTarget(path), maxBytes);
    }

    public String readText(String path) {
        return new String(readBytes(path, DEFAULT_TEXT_LIMIT), StandardCharsets.UTF_8);
    }

    public void write(String path, byte[] content) {
        if (content == null) {
            throw new IllegalArgumentException("content 不能为空");
        }
        backend.write(requireTarget(path), content);
    }

    public void writeText(String path, String content) {
        if (content == null) {
            throw new IllegalArgumentException("content 不能为空");
        }
        write(path, content.getBytes(StandardCharsets.UTF_8));
    }

    public ExecResult exec(String command, Duration timeout) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command 不能为空");
        }
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new IllegalArgumentException("timeout 必须大于 0");
        }
        return backend.exec(command, timeout);
    }

    public List<SearchHit> search(SearchQuery query) {
        Objects.requireNonNull(query, "query 不能为空");
        if (query.pattern() == null || query.pattern().isBlank()) {
            throw new IllegalArgumentException("pattern 不能为空");
        }
        return backend.search(relative(query.basePath()), query);
    }

    public String relativePath(String path) {
        return relative(path);
    }

    public String fullPath(String relativePath) {
        return paths.full(relativePath == null ? "" : relativePath);
    }

    public String displayPath(String relativePath) {
        return relativePath == null || relativePath.isEmpty() ? "." : relativePath;
    }

    private String relative(String path) {
        return paths.relative(path);
    }

    private String requireTarget(String path) {
        String rel = relative(path);
        if (rel.isEmpty()) {
            throw new IllegalArgumentException("path 不能指向工作区根目录");
        }
        return rel;
    }

    static List<SearchHit> genericSearch(Backend backend, String baseRel, SearchQuery query) {
        Pattern regex = null;
        if (query.contentSearch()) {
            try {
                regex = Pattern.compile(query.pattern());
            } catch (PatternSyntaxException error) {
                throw new IllegalStateException("search failed: " + error.getMessage(), error);
            }
        }
        List<SearchHit> hits = new ArrayList<>();
        List<String[]> pending = new ArrayList<>();
        pending.add(new String[]{baseRel, "0"});
        int visited = 0;
        while (!pending.isEmpty() && visited < MAX_WALK_ENTRIES && hits.size() < MAX_SEARCH_HITS) {
            String[] current = pending.remove(pending.size() - 1);
            String dirRel = current[0];
            int depth = Integer.parseInt(current[1]);
            List<Entry> entries;
            try {
                entries = backend.list(dirRel);
            } catch (RuntimeException error) {
                continue;
            }
            for (Entry entry : entries) {
                if (++visited >= MAX_WALK_ENTRIES || hits.size() >= MAX_SEARCH_HITS) {
                    break;
                }
                String name = entry.name();
                if (entry.directory()) {
                    if (depth < MAX_WALK_DEPTH && !".git".equals(name)) {
                        pending.add(new String[]{entry.path(), String.valueOf(depth + 1)});
                    }
                    continue;
                }
                String relToBase = relativeToBase(baseRel, entry.path());
                if (!query.contentSearch() && !matchesGlob(query.pattern(), relToBase)) {
                    continue;
                }
                if (!query.contentSearch()) {
                    hits.add(new SearchHit(entry.path(), entry.modifiedAt(), 0, null));
                    continue;
                }
                if (query.includeGlob() != null && !query.includeGlob().isBlank()
                        && !matchesGlob(query.includeGlob(), relToBase)) {
                    continue;
                }
                appendTextMatches(backend, entry, regex, hits);
            }
        }
        return List.copyOf(hits);
    }

    private static void appendTextMatches(Backend backend, Entry entry, Pattern regex, List<SearchHit> hits) {
        byte[] bytes;
        try {
            bytes = backend.read(entry.path(), MAX_GREP_FILE_BYTES);
        } catch (RuntimeException error) {
            return;
        }
        int sniff = Math.min(bytes.length, 4096);
        for (int i = 0; i < sniff; i++) {
            if (bytes[i] == 0) {
                return;
            }
        }
        String text = new String(bytes, StandardCharsets.UTF_8);
        String[] lines = text.split("\n", -1);
        for (int i = 0; i < lines.length && hits.size() < MAX_SEARCH_HITS; i++) {
            String line = lines[i];
            if (line.endsWith("\r")) {
                line = line.substring(0, line.length() - 1);
            }
            if (regex.matcher(line).find()) {
                hits.add(new SearchHit(entry.path(), entry.modifiedAt(), i + 1, line));
            }
        }
    }

    private static String relativeToBase(String baseRel, String entryRel) {
        if (baseRel.isEmpty()) {
            return entryRel;
        }
        return entryRel.startsWith(baseRel + "/") ? entryRel.substring(baseRel.length() + 1) : entryRel;
    }

    static boolean matchesGlob(String glob, String path) {
        String normalized = path.replace('\\', '/');
        String regex = globRegex(glob.replace('\\', '/'));
        if (Pattern.compile(regex).matcher(normalized).matches()) {
            return true;
        }
        if (!glob.contains("/")) {
            int slash = normalized.lastIndexOf('/');
            String base = slash >= 0 ? normalized.substring(slash + 1) : normalized;
            return Pattern.compile(regex).matcher(base).matches();
        }
        return false;
    }

    private static String globRegex(String glob) {
        StringBuilder out = new StringBuilder(glob.length() * 2 + 4);
        for (int i = 0; i < glob.length(); i++) {
            char c = glob.charAt(i);
            if (c == '*') {
                if (i + 1 < glob.length() && glob.charAt(i + 1) == '*') {
                    i++;
                    if (i + 1 < glob.length() && glob.charAt(i + 1) == '/') {
                        i++;
                        out.append("(?:.*/)?");
                    } else {
                        out.append(".*");
                    }
                } else {
                    out.append("[^/]*");
                }
            } else if (c == '?') {
                out.append("[^/]");
            } else if (".()[]{}+^$|\\".indexOf(c) >= 0) {
                out.append('\\').append(c);
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    interface Backend {
        Stat stat(String relativePath);

        List<Entry> list(String relativePath);

        byte[] read(String relativePath, long maxBytes);

        void write(String relativePath, byte[] content);

        default ExecResult exec(String command, Duration timeout) {
            throw new ServiceException(400, "WORKSPACE_EXEC_UNSUPPORTED", "当前工作区不支持命令执行");
        }

        default List<SearchHit> search(String baseRelativePath, SearchQuery query) {
            return genericSearch(this, baseRelativePath, query);
        }
    }

    public record Stat(boolean exists, boolean directory, boolean regularFile,
                       long size, long modifiedAt) {
    }

    public record Entry(String name, String path, boolean directory, long size, long modifiedAt) {
    }

    public record ExecResult(Integer exitCode, String output, boolean timedOut) {
    }

    public record SearchQuery(boolean contentSearch, String pattern,
                              String basePath, String includeGlob) {
    }

    public record SearchHit(String path, long modifiedAt, int lineNumber, String lineText) {
    }
}
