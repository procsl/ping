package cn.procsl.ping.boot.ai.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;

/**
 * shell 执行工具（2026-11-27 用户需求）：让大模型在宿主机执行 sh 命令。
 *
 * <p>约定：sh -c 执行、stdout/stderr 合并、30s 超时强杀、输出截断 8000 字符
 * （防止撑爆模型上下文）、返回带退出码。本地开发工具，无沙箱——
 * 工具描述已提示模型避免破坏性操作。</p>
 */
@Component
public class ShellTool {

    static final long TIMEOUT_SECONDS = 30;

    static final int MAX_OUTPUT_CHARS = 8000;

    @Tool(name = "execute_shell",
        description = "在服务器上执行 shell 命令（sh -c），返回退出码、标准输出与错误输出合并结果。"
            + "可用于查看文件、运行脚本、检查进程与环境等。30 秒超时会强制终止，输出过长自动截断。"
            + "命令在宿主机直接执行，请避免删除数据等破坏性操作。")
    public String executeShell(String command) {
        if (command == null || command.isBlank()) {
            return "错误：命令为空";
        }
        try {
            Process process = new ProcessBuilder("sh", "-c", command)
                .redirectErrorStream(true)
                .start();
            // 先异步读流（防管道塞满死塞），再限时等待
            CompletableFuture<String> output = CompletableFuture.supplyAsync(() -> {
                try (InputStream in = process.getInputStream()) {
                    return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                } catch (Exception e) {
                    return "<读取输出失败: " + e.getMessage() + ">";
                }
            });
            boolean finished = process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS);
            if (!finished) {
                process.destroyForcibly();
                return "错误：命令执行超过 " + TIMEOUT_SECONDS + " 秒已强制终止";
            }
            String text = output.get(2, TimeUnit.SECONDS);
            String truncated = text.length() > MAX_OUTPUT_CHARS
                ? text.substring(0, MAX_OUTPUT_CHARS) + "\n…（输出过长已截断）"
                : text;
            return "exit=" + process.exitValue()
                + (truncated.isBlank() ? "\n（无输出）" : "\n" + truncated);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return "错误：执行被中断";
        } catch (Exception e) {
            return "执行失败: " + e.getMessage();
        }
    }
}
