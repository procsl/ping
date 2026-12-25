package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** 内置 shell 命令执行工具，按 OpenCode 约定处理超时、进程树与输出截断。 */
public class ShellTool {

    private static final int MAX_OUTPUT_LENGTH = 30_000;
    private static final long DEFAULT_TIMEOUT_MS = 60_000;
    private static final long MAX_TIMEOUT_MS = 10 * 60_000;
    private static final long SIGKILL_WAIT_MS = 200;

    private final ToolWorkspace workspace;

    public ShellTool(ToolWorkspace workspace) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
    }

    @Tool(name = "shell",
        description = "在工作区根目录执行 bash 命令，返回退出码与合并后的标准输出/错误输出。必须提供简洁的 description；timeout 单位为毫秒，默认 60000，最大 600000；输出超过 30000 字符会截断；超时会终止整个进程组。",
        requiresConfirmation = true,
        resultConverter = PlainTextToolResultConverter.class)
    public String shell(
        @ToolParam(description = "要执行的 bash 命令") String command,
        @ToolParam(description = "超时毫秒数，默认 60000，最大 600000", required = false) Long timeout,
        @ToolParam(description = "5-10 个词简洁描述该命令做什么") String description) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command 不能为空");
        }
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("description 不能为空");
        }
        long effectiveTimeout = effectiveTimeout(timeout);
        Process process = start(command);
        OutputCollector collector = new OutputCollector(process.getInputStream());
        Thread reader = Thread.ofVirtual().start(collector);
        boolean timedOut = false;
        try {
            if (!process.waitFor(effectiveTimeout, TimeUnit.MILLISECONDS)) {
                timedOut = true;
                killTree(process);
                process.waitFor(2, TimeUnit.SECONDS);
            }
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            killTree(process);
            throw new IllegalStateException("shell 执行被中断");
        }
        join(reader);
        Integer exitCode = process.isAlive() ? null : process.exitValue();
        String output = collector.text();
        boolean truncated = collector.truncated();
        StringBuilder result = new StringBuilder();
        result.append("退出码: ").append(exitCode == null ? "未知" : exitCode).append('\n');
        result.append(output.isEmpty() ? "(无输出)" : output);
        if (truncated) {
            result.append("\n\n(Output was truncated due to length limit)");
        }
        if (timedOut) {
            result.append("\n\n(Command timed out after ").append(effectiveTimeout).append(" ms)");
        }
        return result.toString();
    }

    private static long effectiveTimeout(Long timeout) {
        if (timeout == null) {
            return DEFAULT_TIMEOUT_MS;
        }
        if (timeout < 0) {
            throw new IllegalArgumentException("Invalid timeout value: " + timeout
                + ". Timeout must be a positive number.");
        }
        return Math.min(timeout, MAX_TIMEOUT_MS);
    }

    private Process start(String command) {
        List<String> commandLine = new ArrayList<>();
        Path setsid = setsid();
        if (setsid != null) {
            commandLine.add(setsid.toString());
        }
        commandLine.add("bash");
        commandLine.add("-c");
        commandLine.add(command);
        try {
            return new ProcessBuilder(commandLine)
                .directory(workspace.root().toFile())
                .redirectErrorStream(true)
                .start();
        } catch (IOException error) {
            throw new IllegalStateException("启动 shell 失败: " + error.getMessage());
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
        signalGroup("-TERM", pid);
        try {
            Thread.sleep(SIGKILL_WAIT_MS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
        if (process.isAlive()) {
            signalGroup("-KILL", pid);
        }
        process.toHandle().descendants().forEach(ProcessHandle::destroyForcibly);
        process.destroyForcibly();
    }

    private static void signalGroup(String signal, long pid) {
        try {
            Process killer = new ProcessBuilder("kill", signal, "--", "-" + pid)
                .redirectErrorStream(true)
                .start();
            killer.waitFor(500, TimeUnit.MILLISECONDS);
        } catch (IOException | InterruptedException ignored) {
            if (ignored instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static void join(Thread reader) {
        try {
            reader.join(2000);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class OutputCollector implements Runnable {

        private final InputStream input;
        private final StringBuilder output = new StringBuilder();
        private final AtomicReference<Boolean> truncated = new AtomicReference<>(false);

        private OutputCollector(InputStream input) {
            this.input = input;
        }

        @Override
        public void run() {
            byte[] buffer = new byte[4096];
            java.io.ByteArrayOutputStream pending = new java.io.ByteArrayOutputStream();
            try (InputStream stream = input) {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    pending.write(buffer, 0, read);
                    flushLines(pending);
                }
                flushRemaining(pending);
            } catch (IOException ignored) {
                flushRemaining(pending);
            }
        }

        private void flushLines(java.io.ByteArrayOutputStream pending) {
            byte[] bytes = pending.toByteArray();
            int newline = -1;
            for (int index = bytes.length - 1; index >= 0; index--) {
                if (bytes[index] == '\n') {
                    newline = index;
                    break;
                }
            }
            if (newline < 0) {
                return;
            }
            append(new String(bytes, 0, newline + 1, StandardCharsets.UTF_8));
            pending.reset();
            if (newline + 1 < bytes.length) {
                pending.write(bytes, newline + 1, bytes.length - newline - 1);
            }
        }

        private void flushRemaining(java.io.ByteArrayOutputStream pending) {
            if (pending.size() > 0) {
                append(pending.toString(StandardCharsets.UTF_8));
                pending.reset();
            }
        }

        private void append(String text) {
            int remaining = MAX_OUTPUT_LENGTH - output.length();
            if (remaining <= 0) {
                if (!output.isEmpty()) {
                    truncated.set(true);
                }
                return;
            }
            if (text.length() > remaining) {
                output.append(text, 0, remaining);
                truncated.set(true);
                return;
            }
            output.append(text);
        }

        private String text() {
            return output.toString();
        }

        private boolean truncated() {
            return Boolean.TRUE.equals(truncated.get());
        }
    }
}
