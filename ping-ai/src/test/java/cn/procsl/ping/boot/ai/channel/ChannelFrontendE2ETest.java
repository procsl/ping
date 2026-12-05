package cn.procsl.ping.boot.ai.channel;

import cn.procsl.ping.boot.ai.AgentApplication;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

/**
 * 真实前端客户端 E2E：
 * 用 Node 加载 {@code ping-ai/src/main/ts/channel-client.ts} 转译后的 JS，
 * 开多个连接并发执行请求、普通响应、服务端反向请求，验证 session 路由。
 */
@Slf4j
@SpringBootTest(
    classes = {AgentApplication.class, ChannelFrontendE2ETest.FrontendChannel.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
@DisplayName("前端 TS 多会话双向请求响应")
class ChannelFrontendE2ETest {

    private static final int CLIENT_COUNT = 5;
    private static final int TIMEOUT_SECONDS = 120;

    @LocalServerPort
    private int port;

    @Test
    @DisplayName("多个随机 session 并发请求、响应与反向请求不串会话")
    void multipleRandomSessions() throws Exception {
        Path module = Path.of("").toAbsolutePath();
        Path esbuild = module.resolve("src/main/js/node_modules/.bin/esbuild");

        Assumptions.assumeTrue(Files.isExecutable(esbuild),
            "未安装 esbuild，跳过前端 E2E");
        Assumptions.assumeTrue(commandAvailable("node"),
            "未安装 node，跳过前端 E2E");

        Path outDir = module.resolve("target/channel-e2e");
        Files.createDirectories(outDir);
        Path clientModule = outDir.resolve("channel-client.mjs");

        // 用 esbuild 把前端 TS 客户端转成 Node 可加载的 ESM。
        run(module, List.of(
            esbuild.toString(),
            "src/main/ts/channel-client.ts",
            "--format=esm",
            "--platform=node",
            "--target=node20",
            "--outfile=" + clientModule
        ));

        String output = run(module, List.of(
            "node",
            "src/test/js/channel-e2e.mjs",
            clientModule.toString(),
            String.valueOf(port),
            String.valueOf(CLIENT_COUNT)
        ));

        assertTrue(output.contains("\"ok\":true"),
            () -> "前端 E2E 失败:\n" + output);
        log.info("[CHANNEL-E2E] {}", output);
    }

    private static String run(Path directory, List<String> command) throws Exception {
        Path log = Files.createTempFile(directory.resolve("target"), "channel-e2e-", ".log");
        Process process = new ProcessBuilder(command)
            .directory(directory.toFile())
            .redirectErrorStream(true)
            .redirectOutput(log.toFile())
            .start();

        if (!process.waitFor(TIMEOUT_SECONDS, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            fail("命令超时: " + String.join(" ", command)
                + "\n" + Files.readString(log, StandardCharsets.UTF_8));
        }

        String output = Files.readString(log, StandardCharsets.UTF_8);
        assertEquals(0, process.exitValue(),
            () -> "命令失败: " + String.join(" ", command) + "\n" + output);
        return output;
    }

    private static boolean commandAvailable(String command) {
        try {
            Process process = new ProcessBuilder(command, "--version")
                .redirectErrorStream(true)
                .start();
            return process.waitFor(10, TimeUnit.SECONDS) && process.exitValue() == 0;
        } catch (IOException ex) {
            return false;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    @Component
    static class FrontendChannel {

        @Autowired
        private ChannelRequester requester;

        @ChannelMapping("/test/session")
        Map<String, Object> session(ChannelExchange.Parameters parameters) {
            return Map.of("session_id", parameters.sessionId());
        }

        @ChannelMapping(value = "/test/echo", method = "POST")
        Map<String, Object> echo(Map<String, Object> body) {
            return body;
        }

        @ChannelMapping("/test/fail")
        Map<String, Object> fail() {
            throw new IllegalStateException("server boom");
        }

        @ChannelMapping(value = "/test/client_fail", method = "POST")
        Map<String, Object> clientFail() {
            requester.request("POST", "/client/fail", Map.of());
            return Map.of("decision", "unexpected");
        }

        @ChannelMapping(value = "/test/callback", method = "POST")
        Map<String, Object> callback(ChannelExchange.Parameters parameters) {
            // requester 是注入的代理字段，必须自动路由回当前 session。
            JsonNode answer = requester.request(
                "POST", "/client/tool_confirmation", parameters.body());
            return Map.of(
                "decision", answer.path("decision").asString(),
                "client", answer.path("client").asInt(),
                "nonce", answer.path("nonce").asString(),
                "seq", answer.path("seq").asInt());
        }

        @ChannelMapping("/test/stream")
        Flux<String> stream() {
            return Flux.just("chunk-1", "chunk-2", "chunk-3");
        }
    }
}
