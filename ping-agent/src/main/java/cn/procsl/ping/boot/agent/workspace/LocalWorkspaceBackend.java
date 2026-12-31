package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.workspace.Workspace.Entry;
import cn.procsl.ping.boot.agent.workspace.Workspace.ExecResult;
import cn.procsl.ping.boot.agent.workspace.Workspace.SearchHit;
import cn.procsl.ping.boot.agent.workspace.Workspace.SearchQuery;
import cn.procsl.ping.boot.agent.workspace.Workspace.Stat;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;

final class LocalWorkspaceBackend implements WorkspaceBackend {

    private static final int MAX_CAPTURE_CHARS = 1_000_000;

    private final Path root;
    private final Ripgrep ripgrep;

    LocalWorkspaceBackend(Path root, Ripgrep ripgrep) {
        this.root = root.toAbsolutePath().normalize();
        this.ripgrep = ripgrep;
    }

    static LocalWorkspaceBackend.Config configOf(java.util.Map<String, Object> config) {
        Object raw = config.get("root");
        String value = raw == null ? null : raw.toString().trim();
        if (value == null || value.isEmpty()) {
            throw new IllegalArgumentException("local 工作区必须指定 config.root");
        }
        return new LocalWorkspaceBackend.Config(value);
    }

    record Config(String root) {
    }

    @Override
    public Stat stat(String relativePath) {
        Path path = path(relativePath);
        if (!Files.exists(path)) {
            return new Stat(false, false, false, 0, 0);
        }
        try {
            return new Stat(true, Files.isDirectory(path), Files.isRegularFile(path),
                Files.isRegularFile(path) ? Files.size(path) : 0, mtime(path));
        } catch (IOException error) {
            throw new IllegalArgumentException("读取文件信息失败: " + error.getMessage(), error);
        }
    }

    @Override
    public List<Entry> list(String relativePath) {
        Path dir = path(relativePath);
        List<Entry> result = new ArrayList<>();
        try (Stream<Path> stream = Files.list(dir)) {
            List<Path> paths = stream.limit(10_000).toList();
            for (Path item : paths) {
                String rel = root.relativize(item).toString().replace('\\', '/');
                String name = item.getFileName() == null ? item.toString() : item.getFileName().toString();
                result.add(new Entry(name, rel, Files.isDirectory(item), sizeOf(item), mtime(item)));
            }
        } catch (IOException error) {
            throw new IllegalArgumentException("读取目录失败: " + error.getMessage(), error);
        }
        return result;
    }

    @Override
    public byte[] read(String relativePath, long maxBytes) {
        Path path = path(relativePath);
        try {
            long size = Files.size(path);
            if (size > maxBytes) {
                throw new IllegalArgumentException("文件过大，最大允许 " + maxBytes + " 字节: " + path);
            }
            return Files.readAllBytes(path);
        } catch (IOException error) {
            throw new IllegalArgumentException("读取文件失败: " + error.getMessage(), error);
        }
    }

    @Override
    public void write(String relativePath, byte[] content) {
        Path path = path(relativePath);
        try {
            Path parent = path.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.write(path, content, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
        } catch (IOException error) {
            throw new IllegalArgumentException("写入文件失败: " + error.getMessage(), error);
        }
    }

    @Override
    public ExecResult exec(String command, Duration timeout) {
        List<String> commandLine = new ArrayList<>();
        Path setsid = setsid();
        if (setsid != null) {
            commandLine.add(setsid.toString());
        }
        commandLine.add("bash");
        commandLine.add("-c");
        commandLine.add(command);
        Process process;
        try {
            process = new ProcessBuilder(commandLine).directory(root.toFile())
                .redirectErrorStream(true).start();
        } catch (IOException error) {
            throw new IllegalStateException("启动 shell 失败: " + error.getMessage(), error);
        }
        StringBuilder output = new StringBuilder();
        Thread reader = Thread.ofVirtual().start(() -> collect(process.getInputStream(), output));
        boolean timedOut = false;
        try {
            if (!process.waitFor(timeout.toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS)) {
                timedOut = true;
                killTree(process);
                process.waitFor(2, java.util.concurrent.TimeUnit.SECONDS);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            killTree(process);
            throw new IllegalStateException("shell 执行被中断", error);
        }
        try {
            reader.join(2_000);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
        Integer exitCode = process.isAlive() ? null : process.exitValue();
        synchronized (output) {
            return new ExecResult(exitCode, output.toString(), timedOut);
        }
    }

    @Override
    public List<SearchHit> search(String baseRelativePath, SearchQuery query) {
        Path searchPath = path(baseRelativePath);
        if (query.contentSearch()) {
            if (!Files.exists(searchPath)) {
                throw new IllegalArgumentException("路径不存在: " + searchPath);
            }
            List<String> args = new ArrayList<>(List.of(
                "-nH", "--field-match-separator=|", "--regexp", query.pattern()));
            if (query.includeGlob() != null && !query.includeGlob().isBlank()) {
                args.add("--glob");
                args.add(query.includeGlob());
            }
            args.add(searchPath.toString());
            Ripgrep.RunResult result = ripgrep.run(root, args);
            if (result.exitCode() == 1) {
                return List.of();
            }
            if (result.exitCode() != 0) {
                throw new IllegalStateException("ripgrep failed: " + result.stderr().trim());
            }
            return parseGrep(result.stdout());
        }
        if (!Files.isDirectory(searchPath)) {
            throw new IllegalArgumentException("目录不存在: " + searchPath);
        }
        List<String> args = List.of("--files", "--follow", "--hidden", "--glob=!.git/*",
            "--glob=" + query.pattern());
        Ripgrep.RunResult result = ripgrep.run(searchPath, args);
        if (result.exitCode() == 1) {
            return List.of();
        }
        if (result.exitCode() != 0) {
            throw new IllegalStateException("ripgrep failed: " + result.stderr().trim());
        }
        List<SearchHit> hits = new ArrayList<>();
        for (String line : result.stdout().lines().filter(s -> !s.isEmpty()).toList()) {
            Path full = searchPath.resolve(line).normalize();
            Path abs = full.isAbsolute() ? full : full.toAbsolutePath().normalize();
            if (!abs.startsWith(root)) {
                continue;
            }
            String rel = root.relativize(abs).toString().replace('\\', '/');
            hits.add(new SearchHit(rel, mtime(abs), 0, null));
        }
        return hits;
    }

    private List<SearchHit> parseGrep(String stdout) {
        String trimmed = stdout.trim();
        if (trimmed.isEmpty()) {
            return List.of();
        }
        List<SearchHit> hits = new ArrayList<>();
        for (String line : trimmed.split("\n")) {
            if (line.isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\|", -1);
            if (parts.length < 3 || parts[0].isEmpty() || parts[1].isEmpty()) {
                continue;
            }
            try {
                int lineNumber = Integer.parseInt(parts[1]);
                Path file = Path.of(parts[0]);
                Path abs = (file.isAbsolute() ? file : root.resolve(file)).normalize();
                if (!abs.startsWith(root)) {
                    continue;
                }
                String rel = root.relativize(abs).toString().replace('\\', '/');
                long modified = mtime(abs);
                String text = String.join("|", java.util.Arrays.copyOfRange(parts, 2, parts.length));
                hits.add(new SearchHit(rel, modified, lineNumber, text));
            } catch (NumberFormatException ignored) {
            }
        }
        return hits;
    }

    private Path path(String relativePath) {
        return relativePath == null || relativePath.isEmpty() ? root : root.resolve(relativePath).normalize();
    }

    private static long sizeOf(Path path) {
        try {
            return Files.isRegularFile(path) ? Files.size(path) : 0;
        } catch (IOException error) {
            return 0;
        }
    }

    private static long mtime(Path path) {
        try {
            return Files.getLastModifiedTime(path).toMillis();
        } catch (IOException error) {
            return 0;
        }
    }

    private static void collect(InputStream input, StringBuilder target) {
        try (InputStream stream = input) {
            byte[] buffer = new byte[8192];
            int read;
            while ((read = stream.read(buffer)) != -1) {
                String chunk = new String(buffer, 0, read, StandardCharsets.UTF_8);
                synchronized (target) {
                    if (target.length() < MAX_CAPTURE_CHARS) {
                        int keep = (int) Math.min(chunk.length(), MAX_CAPTURE_CHARS - target.length());
                        target.append(chunk, 0, keep);
                    }
                }
            }
        } catch (IOException ignored) {
        }
    }

    private static Path setsid() {
        for (String candidate : List.of("/usr/bin/setsid", "/bin/setsid")) {
            Path path = Path.of(candidate);
            if (Files.isExecutable(path)) {
                return path;
            }
        }
        return null;
    }

    private static void killTree(Process process) {
        long pid = process.pid();
        List<ProcessHandle> descendants = process.toHandle().descendants().toList();
        signalGroup("-TERM", pid);
        try {
            Thread.sleep(200);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
        signalGroup("-KILL", pid);
        descendants.forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static void signalGroup(String signal, long pid) {
        try {
            Process killer = new ProcessBuilder("kill", signal, "--", "-" + pid)
                .redirectErrorStream(true).start();
            killer.waitFor(500, java.util.concurrent.TimeUnit.MILLISECONDS);
        } catch (IOException | InterruptedException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
