package cn.procsl.ping.boot.ai.core;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;

/** ripgrep 可执行文件定位与执行封装。 */
@Component
public class Ripgrep {

    private static final int MAX_CAPTURE_BYTES = 20 * 1024 * 1024;

    private final Path configured;
    private volatile Path resolved;

    public Ripgrep(@Value("${ping.ai.ripgrep:}") String configured) {
        this.configured = configured == null || configured.isBlank()
            ? null : Path.of(configured).toAbsolutePath().normalize();
    }

    public RunResult run(Path cwd, List<String> arguments) {
        List<String> command = new ArrayList<>(arguments.size() + 1);
        command.add(executable().toString());
        command.addAll(arguments);
        Process process;
        try {
            process = new ProcessBuilder(command)
                .directory(cwd.toFile())
                .start();
        } catch (IOException error) {
            throw new IllegalStateException("启动 ripgrep 失败: " + error.getMessage());
        }
        AtomicReference<byte[]> stdout = new AtomicReference<>(new byte[0]);
        AtomicReference<byte[]> stderr = new AtomicReference<>(new byte[0]);
        Thread outReader = Thread.ofVirtual().start(
            () -> stdout.set(readBytes(process.getInputStream())));
        Thread errReader = Thread.ofVirtual().start(
            () -> stderr.set(readBytes(process.getErrorStream())));
        try {
            int exitCode = process.waitFor();
            outReader.join();
            errReader.join();
            return new RunResult(exitCode,
                new String(stdout.get(), StandardCharsets.UTF_8),
                new String(stderr.get(), StandardCharsets.UTF_8));
        } catch (InterruptedException error) {
            process.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IllegalStateException("ripgrep 执行被中断");
        }
    }

    private static byte[] readBytes(InputStream input) {
        try (InputStream stream = input; ByteArrayOutputStream output = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int remaining = MAX_CAPTURE_BYTES;
            int read;
            while ((read = stream.read(buffer)) != -1) {
                if (remaining > 0) {
                    int take = Math.min(read, remaining);
                    output.write(buffer, 0, take);
                    remaining -= take;
                }
            }
            return output.toByteArray();
        } catch (IOException ignored) {
            return new byte[0];
        }
    }

    private Path executable() {
        Path current = resolved;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (resolved == null) {
                resolved = locate();
            }
            if (resolved == null) {
                throw new IllegalStateException(
                    "未找到 ripgrep (rg)，请安装 ripgrep 或配置 ping.ai.ripgrep");
            }
            return resolved;
        }
    }

    private Path locate() {
        if (configured != null && Files.isExecutable(configured)) {
            return configured;
        }
        List<Path> candidates = new ArrayList<>();
        String executableName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT)
            .contains("win") ? "rg.exe" : "rg";
        String pathEnv = System.getenv("PATH");
        if (pathEnv != null) {
            for (String directory : pathEnv.split(File.pathSeparator)) {
                if (!directory.isBlank()) {
                    candidates.add(Path.of(directory).resolve(executableName));
                }
            }
        }
        Path home = Path.of(System.getProperty("user.home", "."));
        candidates.add(home.resolve(".cache/opencode/bin/rg"));
        candidates.add(home.resolve(".local/share/opencode/bin/rg"));
        candidates.add(home.resolve(".local/bin/rg"));
        candidates.add(Path.of("/usr/bin/rg"));
        candidates.add(Path.of("/usr/local/bin/rg"));
        Path cache = home.resolve(".cache/opencode/bin/ripgrep");
        if (Files.isDirectory(cache)) {
            try (Stream<Path> versions = Files.list(cache)) {
                versions.sorted(Comparator.reverseOrder())
                    .map(version -> version.resolve(executableName))
                    .forEach(candidates::add);
            } catch (IOException ignored) {
            }
        }
        for (Path candidate : candidates) {
            if (Files.isRegularFile(candidate) && Files.isExecutable(candidate)) {
                return candidate.toAbsolutePath().normalize();
            }
        }
        return null;
    }

    public record RunResult(int exitCode, String stdout, String stderr) {
    }
}
