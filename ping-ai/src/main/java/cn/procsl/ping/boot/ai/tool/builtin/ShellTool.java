package cn.procsl.ping.boot.ai.tool.builtin;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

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

/** 内置 shell 命令执行工具，按 OpenCode 约定处理超时、进程树与输出截断。 */
public class ShellTool {

    private static final int MAX_OUTPUT_LENGTH = 30_000;
    private static final int HEAD_LIMIT = 20_000;
    private static final int TAIL_LIMIT = MAX_OUTPUT_LENGTH - HEAD_LIMIT;
    private static final long DEFAULT_TIMEOUT_MS = 60_000;
    private static final long MAX_TIMEOUT_MS = 10 * 60_000;
    private static final long SIGKILL_WAIT_MS = 200;

    private final ToolWorkspace workspace;

    public ShellTool(ToolWorkspace workspace) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
    }

    @Tool(name = "shell",
        description = "在工作区根目录执行 bash 命令，返回退出码与合并后的标准输出/错误输出。timeout 单位为毫秒（必须为正数），默认 60000，最大 600000；输出超过 30000 字符时保留首尾并省略中间部分；超时会终止整个进程组。",
        requiresConfirmation = true,
        resultConverter = PlainTextToolResultConverter.class)
    public String shell(
        @ToolParam(description = "要执行的 bash 命令") String command,
        @ToolParam(description = "超时毫秒数（正整数），默认 60000，最大 600000", required = false) Long timeout,
        @ToolParam(description = "可选：简短说明该命令用途（仅作备注，不影响执行）", required = false) String description) {
        if (command == null || command.isBlank()) {
            throw new IllegalArgumentException("command 不能为空");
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
        if (output.isEmpty()) {
            result.append("(无输出)");
        } else if (truncated) {
            result.append(collector.head()).append("\n...(中间输出已省略)...\n").append(collector.tail());
        } else {
            result.append(output);
        }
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
        if (timeout <= 0) {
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
        List<ProcessHandle> descendants = process.toHandle().descendants().toList();
        signalGroup("-TERM", pid);
        try {
            Thread.sleep(SIGKILL_WAIT_MS);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
        signalGroup("-KILL", pid);
        descendants.forEach(ProcessHandle::destroyForcibly);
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

        private final java.io.Reader reader;
        private final StringBuilder head = new StringBuilder();
        private final StringBuilder tail = new StringBuilder();
        private long totalChars;

        private OutputCollector(InputStream input) {
            this.reader = new java.io.InputStreamReader(input, StandardCharsets.UTF_8);
        }

        @Override
        public void run() {
            char[] buffer = new char[4096];
            try (java.io.Reader stream = reader) {
                int read;
                while ((read = stream.read(buffer)) != -1) {
                    append(new String(buffer, 0, read));
                }
            } catch (IOException ignored) {
            }
        }

        private void append(String text) {
            long before = totalChars;
            totalChars += text.length();
            int headRemaining = HEAD_LIMIT - head.length();
            if (headRemaining > 0) {
                head.append(text, 0, Math.min(headRemaining, text.length()));
            }
            int beyondHead = (int) Math.max(0L, before + text.length() - Math.max(before, HEAD_LIMIT));
            if (beyondHead > 0) {
                String part = text.substring(text.length() - beyondHead);
                tail.append(part);
                if (tail.length() > TAIL_LIMIT) {
                    tail.delete(0, tail.length() - TAIL_LIMIT);
                }
            }
        }

        private String head() {
            return head.toString();
        }

        private String tail() {
            return tail.toString();
        }

        private String text() {
            return head.toString() + tail;
        }

        private boolean truncated() {
            return totalChars > MAX_OUTPUT_LENGTH;
        }
    }
}
