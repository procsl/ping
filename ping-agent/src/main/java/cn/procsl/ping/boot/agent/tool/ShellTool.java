package cn.procsl.ping.boot.agent.tool;

import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.time.Duration;
import java.util.Objects;

public class ShellTool {

    private static final int MAX_OUTPUT_LENGTH = 30_000;
    private static final int HEAD_LIMIT = 20_000;
    private static final int TAIL_LIMIT = MAX_OUTPUT_LENGTH - HEAD_LIMIT;
    private static final long DEFAULT_TIMEOUT_MS = 60_000;
    private static final long MAX_TIMEOUT_MS = 10 * 60_000;

    private final Workspace workspace;

    public ShellTool(Workspace workspace) {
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
        Workspace.ExecResult result = workspace.exec(command, Duration.ofMillis(effectiveTimeout));
        String output = result.output() == null ? "" : result.output();
        boolean truncated = output.length() > MAX_OUTPUT_LENGTH;
        StringBuilder text = new StringBuilder();
        text.append("退出码: ").append(result.exitCode() == null ? "未知" : result.exitCode()).append('\n');
        if (output.isEmpty()) {
            text.append("(无输出)");
        } else if (truncated) {
            text.append(output, 0, HEAD_LIMIT).append("\n...(中间输出已省略)...\n")
                .append(output, output.length() - TAIL_LIMIT, output.length());
        } else {
            text.append(output);
        }
        if (truncated) {
            text.append("\n\n(Output was truncated due to length limit)");
        }
        if (result.timedOut()) {
            text.append("\n\n(Command timed out after ").append(effectiveTimeout).append(" ms)");
        }
        return text.toString();
    }

    private static long effectiveTimeout(Long timeout) {
        if (timeout == null) return DEFAULT_TIMEOUT_MS;
        if (timeout <= 0) {
            throw new IllegalArgumentException("Invalid timeout value: " + timeout + ". Timeout must be a positive number.");
        }
        return Math.min(timeout, MAX_TIMEOUT_MS);
    }
}
