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
import java.time.Duration;
import java.util.ArrayList;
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
    classes = {AgentApplication.class, FrontendE2ETest.FrontendChannel.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
@DisplayName("前端 TS 多会话双向请求响应")
class FrontendE2ETest {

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

    @Test
    @DisplayName("WebSocket 意外断开后自动重连，本地停止消费不影响底层连接")
    void reconnectsAfterUnexpectedDisconnect() throws Exception {
        Path module = Path.of("").toAbsolutePath();
        Path esbuild = module.resolve("src/main/js/node_modules/.bin/esbuild");

        Assumptions.assumeTrue(Files.isExecutable(esbuild), "未安装 esbuild，跳过前端 E2E");
        Assumptions.assumeTrue(commandAvailable("node"), "未安装 node，跳过前端 E2E");

        Path outDir = module.resolve("target/channel-e2e");
        Files.createDirectories(outDir);
        Path clientModule = outDir.resolve("channel-client.mjs");
        compileChannelClient(module, esbuild, clientModule);

        String output = run(module, List.of(
            "node",
            "src/test/js/channel-reconnect-e2e.mjs",
            clientModule.toString(),
            String.valueOf(port)
        ));
        assertTrue(output.contains("\"ok\":true"), () -> "前端重连 E2E 失败:\n" + output);
    }

    @Test
    @DisplayName("前端通道、会话恢复与设置界面单元测试")
    void reconnectUnitTests() throws Exception {
        Path module = Path.of("").toAbsolutePath();
        Path esbuild = module.resolve("src/main/js/node_modules/.bin/esbuild");

        Assumptions.assumeTrue(Files.isExecutable(esbuild), "未安装 esbuild，跳过前端测试");
        Assumptions.assumeTrue(commandAvailable("node"), "未安装 node，跳过前端测试");

        Path outDir = module.resolve("target/channel-e2e");
        List<String> testSources = List.of(
            "src/test/ts/reconnect-recovery.test.ts",
            "src/test/ts/transport-fallback.test.ts",
            "src/test/ts/settings-ui.test.ts",
            "src/test/ts/settings-ui-components.test.ts",
            "src/test/ts/workspace.test.ts");
        for (String source : testSources) {
            String name = Path.of(source).getFileName().toString().replace(".ts", ".mjs");
            boolean componentTest = source.contains("settings-ui-components");
            Path bundleDir = componentTest
                ? module.resolve("src/main/js/target/channel-e2e") : outDir;
            Files.createDirectories(bundleDir);
            Path bundle = bundleDir.resolve(name);
            List<String> bundleCommand = new ArrayList<>(List.of(
                esbuild.toString(),
                source,
                "--bundle",
                "--platform=node",
                "--format=esm",
                "--banner:js=import {createRequire} from \"node:module\"; const require = createRequire(import.meta.url);",
                "--target=node20",
                "--outfile=" + bundle
            ));
            if (componentTest) {
                bundleCommand.add("--external:jsdom");
            }
            run(module, bundleCommand);
            List<String> testCommand = componentTest
                ? List.of("node", "--test", "--test-force-exit", bundle.toString())
                : List.of("node", "--test", bundle.toString());
            String output = run(module, testCommand);
            assertTrue(output.contains("# fail 0"),
                () -> "前端单元测试失败: " + source + "\n" + output);
        }
    }

    private static void compileChannelClient(Path module, Path esbuild, Path output)
        throws Exception {
        run(module, List.of(
            esbuild.toString(),
            "src/main/ts/channel-client.ts",
            "--format=esm",
            "--platform=node",
            "--target=node20",
            "--outfile=" + output
        ));
    }

    private static String run(Path directory, List<String> command) throws Exception {
        Path log = Files.createTempFile(directory.resolve("target"), "channel-e2e-", ".log");
        ProcessBuilder builder = new ProcessBuilder(command)
            .directory(directory.toFile());
        Path nodeModules = directory.resolve("src/main/js/node_modules").toAbsolutePath();
        String existingNodePath = builder.environment().get("NODE_PATH");
        builder.environment().put("NODE_PATH",
            existingNodePath == null || existingNodePath.isBlank()
                ? nodeModules.toString() : nodeModules + ":" + existingNodePath);
        Process process = builder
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
    public static class FrontendChannel {

        @Autowired
        private Requester requester;

        @Mapping("/test/session")
        public Map<String, Object> session(Exchange.Parameters parameters) {
            return Map.of("session_id", parameters.connectionId());
        }

        @Mapping(value = "/test/echo", method = "POST")
        public Map<String, Object> echo(Map<String, Object> body) {
            return body;
        }

        @Mapping("/test/fail")
        public Map<String, Object> fail() {
            throw new IllegalStateException("server boom");
        }

        @Mapping(value = "/test/client_fail", method = "POST")
        public Map<String, Object> clientFail() {
            requester.request("POST", "/client/fail", Map.of());
            return Map.of("decision", "unexpected");
        }

        @Mapping(value = "/test/callback", method = "POST")
        public Map<String, Object> callback(Exchange.Parameters parameters) {
            // requester 是注入的代理字段，必须自动路由回当前 session。
            JsonNode answer = requester.request(
                "POST", "/client/tool_confirmation", parameters.body());
            return Map.of(
                "decision", answer.path("decision").asString(),
                "client", answer.path("client").asInt(),
                "nonce", answer.path("nonce").asString(),
                "seq", answer.path("seq").asInt());
        }

        @Mapping("/test/stream")
        public Flux<String> stream() {
            return Flux.just("chunk-1", "chunk-2", "chunk-3");
        }

        @Mapping("/test/slow-stream")
        public Flux<String> slowStream() {
            return Flux.interval(Duration.ofMillis(40))
                .take(50)
                .map(index -> "chunk-" + index);
        }
    }
}
