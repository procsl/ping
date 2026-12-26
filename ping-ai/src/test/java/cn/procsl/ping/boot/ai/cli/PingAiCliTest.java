package cn.procsl.ping.boot.ai.cli;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.PrintStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("PingAiCli 端到端 HTTP 交互")
class PingAiCliTest {

    private HttpServer server;
    private String baseUrl;
    private final List<String> runBodies = new CopyOnWriteArrayList<>();
    private final List<String> uploads = new CopyOnWriteArrayList<>();
    private final JsonMapper json = JsonMapper.builder().build();
    private volatile String ndjsonResponse;
    private volatile int runHttpStatus = 200;
    private volatile String runErrorBody = "";

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();
        runBodies.clear();
        uploads.clear();
        ndjsonResponse = lines(
            event("run.started", "{\"session_id\":\"ses_cli1\"}"),
            event("llm.text.delta", "{\"text\":\"你好\"}"),
            event("llm.text.delta", "{\"text\":\"，世界\"}"),
            event("run.finished", "{\"session_id\":\"ses_cli1\",\"status\":\"completed\"}"));
        runHttpStatus = 200;
        runErrorBody = "";

        server.createContext("/", exchange -> {
            String path = exchange.getRequestURI().getPath();
            String method = exchange.getRequestMethod();
            if ("GET".equals(method) && "/v1/ai/agent-configs".equals(path)) {
                respond(exchange, 200, "[{\"id\":7,\"name\":\"reviewer\"}]");
            } else if ("GET".equals(method) && "/v1/ai/model-configs".equals(path)) {
                respond(exchange, 200, "[{\"id\":11,\"name\":\"快模型\",\"model\":\"provider/fast\"}]");
            } else if ("POST".equals(method) && "/v1/ai/files".equals(path)) {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                uploads.add(exchange.getRequestHeaders().getFirst("Content-Type") + "\n" + body);
                respond(exchange, 201, "{\"id\":\"file-abc\"}");
            } else if ("POST".equals(method) && "/v1/ai/runs".equals(path)) {
                runBodies.add(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
                if (runHttpStatus >= 300) {
                    respond(exchange, runHttpStatus, runErrorBody);
                } else {
                    byte[] bytes = ndjsonResponse.getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/x-ndjson");
                    exchange.sendResponseHeaders(200, bytes.length);
                    try (OutputStream os = exchange.getResponseBody()) {
                        os.write(bytes);
                    }
                }
            } else {
                respond(exchange, 404, "{\"error_message\":\"not found\"}");
            }
        });
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("default 格式把文本写到 stdout、会话 ID 写到 stderr，退出码 0")
    void defaultFormatStreamsTextToStdout() {
        Capture cap = run("run", "--server", baseUrl, "介绍一下项目");

        assertEquals(0, cap.code);
        assertEquals("你好，世界\n", cap.out);
        assertTrue(cap.err.contains("ses_cli1"));
        assertFalse(cap.err.contains("你好，世界"), "stderr 不应混入正文");
        assertEquals(1, runBodies.size());
        assertTrue(runBodies.get(0).contains("\"text\":\"介绍一下项目\""));
    }

    @Test
    @DisplayName("json 格式原样输出 NDJSON 行，stdout 无多余文本")
    void jsonFormatPassesNdjsonThrough() {
        Capture cap = run("run", "--attach", baseUrl, "--format", "json", "hi");

        assertEquals(0, cap.code);
        assertEquals(ndjsonResponse.stripTrailing() + "\n", cap.out);
        assertFalse(cap.err.contains("你好"));
    }

    @Test
    @DisplayName("输出不带换行时 default 补一个换行；approval_denied / failed 退出码 1 且错误进 stderr")
    void nonCompletedStatusesExitOneAndErrorsToStderr() {
        ndjsonResponse = event("llm.text.delta", "{\"text\":\"只有半句\"}") + "\n"
            + event("run.finished", "{\"status\":\"completed\"}");
        Capture partial = run("run", "--server", baseUrl, "hi");
        assertEquals(0, partial.code);
        assertEquals("只有半句\n", partial.out);

        ndjsonResponse = event("run.finished",
            "{\"status\":\"approval_denied\",\"error_message\":\"审批被拒\"}");
        Capture denied = run("run", "--server", baseUrl, "hi");
        assertEquals(1, denied.code);
        assertEquals("", denied.out);
        assertTrue(denied.err.contains("approval_denied") && denied.err.contains("审批被拒"));

        ndjsonResponse = event("run.finished", "{\"status\":\"failed\",\"error_message\":\"模型挂了\"}");
        Capture failed = run("run", "--server", baseUrl, "hi");
        assertEquals(1, failed.code);
        assertTrue(failed.err.contains("模型挂了"));
    }

    @Test
    @DisplayName("流缺少 run.finished 或非 JSON 行时容错且异常结束退出码非 0")
    void missingFinishedOrGarbageLine() {
        ndjsonResponse = event("llm.text.delta", "{\"text\":\"片段\"}") + "\n";
        Capture truncated = run("run", "--server", baseUrl, "hi");
        assertEquals(1, truncated.code);
        assertTrue(truncated.err.contains("run.finished"));

        ndjsonResponse = "this-is-not-json\n"
            + event("run.finished", "{\"status\":\"completed\"}") + "\n";
        Capture garbage = run("run", "--server", baseUrl, "hi");
        assertEquals(0, garbage.code);
        assertTrue(garbage.err.contains("非 JSON"));
    }

    @Test
    @DisplayName("HTTP 400 映射退出码 2，其它 HTTP 错误映射退出码 1，stdout 保持干净")
    void httpErrorsMapToExitCodes() {
        runHttpStatus = 400;
        runErrorBody = "{\"error_code\":\"INVALID_ARGUMENT\",\"error_message\":\"提示词不能为空\"}";
        Capture bad = run("run", "--server", baseUrl, "hi");
        assertEquals(2, bad.code);
        assertEquals("", bad.out);
        assertTrue(bad.err.contains("提示词不能为空"));

        runHttpStatus = 404;
        runErrorBody = "{\"error_code\":\"SESSION_NOT_FOUND\",\"error_message\":\"会话不存在\"}";
        Capture missing = run("run", "--server", baseUrl, "hi");
        assertEquals(1, missing.code);
        assertTrue(missing.err.contains("会话不存在"));

        runHttpStatus = 500;
        runErrorBody = "internal server exploded";
        Capture internal = run("run", "--server", baseUrl, "hi");
        assertEquals(1, internal.code);
        assertTrue(internal.err.contains("internal server exploded"));
    }

    @Test
    @DisplayName("--file 上传并写入 file_ids；--agent/--model 支持名称与原始模型名；完整透传控制参数")
    void uploadsFilesResolvesNamesAndBuildsRequestBody() throws Exception {
        Path tempDir = Files.createTempDirectory("ping-cli-test");
        try {
            Path fileA = tempDir.resolve("a.java");
            Files.writeString(fileA, "class A { String s = \"中文\"; }\n");
            Path fileB = tempDir.resolve("b.txt");
            Files.writeString(fileB, "hello B");

            Capture cap = run("run", "--server", baseUrl,
                "--dir", tempDir.toString(),
                "-f", "a.java", "--file", "b.txt",
                "--agent", "reviewer", "-m", "快模型",
                "-s", "ses_target", "--fork", "--archived", "--auto",
                "--title", "标题", "--permission", "shell:git *:allow",
                "审查附件");

            assertEquals(0, cap.code, cap.err);
            assertEquals(2, uploads.size());
            assertTrue(uploads.get(0).contains("filename=\"a.java\""));
            assertTrue(uploads.get(0).contains("中文"));
            JsonNode body = json.readTree(runBodies.get(0));
            assertEquals("ses_target", body.get("session_id").asString());
            assertEquals(2, body.get("file_ids").size());
            assertEquals("file-abc", body.get("file_ids").get(0).asString());
            assertEquals(7L, body.get("agent_id").asLong());
            assertEquals(11L, body.get("model_id").asLong());
            assertEquals(Boolean.TRUE, body.get("fork").asBoolean());
            assertEquals(Boolean.TRUE, body.get("archived").asBoolean());
            assertEquals(Boolean.TRUE, body.get("auto").asBoolean());
            assertEquals("标题", body.get("title").asString());
            assertEquals("allow", body.get("permissions").get(0).get("effect").asString());

            run("run", "--server", baseUrl, "-m", "provider/custom-model", "hi");
            JsonNode rawModelBody = json.readTree(runBodies.get(runBodies.size() - 1));
            assertEquals("provider/custom-model", rawModelBody.get("model_name").asString());
            assertFalse(rawModelBody.has("model_id"));
        } finally {
            Files.deleteIfExists(tempDir.resolve("a.java"));
            Files.deleteIfExists(tempDir.resolve("b.txt"));
            Files.deleteIfExists(tempDir);
        }
    }

    @Test
    @DisplayName("未知 Agent、不存在的文件、参数错误在发起运行请求前以退出码 2 失败")
    void preflightFailuresExitTwoWithoutRunRequest() {
        Capture unknownAgent = run("run", "--server", baseUrl, "--agent", "nobody", "hi");
        assertEquals(2, unknownAgent.code);
        assertTrue(unknownAgent.err.contains("找不到 Agent"));

        Capture missingFile = run("run", "--server", baseUrl, "-f", "/tmp/does-not-exist-ping.xyz", "hi");
        assertEquals(2, missingFile.code);

        Capture badArgs = run("run", "--server", baseUrl, "--fork", "hi");
        assertEquals(2, badArgs.code);
        assertTrue(badArgs.out.isEmpty());

        assertTrue(runBodies.isEmpty(), "预检失败不应发起 run 请求");
    }

    @Test
    @DisplayName("entry 只对 run 子命令生效；帮助退出码 0 且输出到 stdout；连不上服务退出码 1")
    void entryContractHelpAndConnectionFailure() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        assertNull(PingAiCli.entry(new String[]{"--server.port=9999"},
            new PrintStream(out), new PrintStream(err)));

        Integer helpCode = PingAiCli.entry(new String[]{"run", "--help"},
            new PrintStream(out), new PrintStream(err));
        assertEquals(0, helpCode);
        assertTrue(out.toString(StandardCharsets.UTF_8).contains("--format"));

        Capture connFail = run("run", "--server", "http://127.0.0.1:1", "hi");
        assertEquals(1, connFail.code);
        assertEquals("", connFail.out);
    }

    private Capture run(String... args) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Integer code = PingAiCli.entry(args, new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
        assertNotNull(code);
        return new Capture(code, out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private static String event(String type, String payloadJson) {
        return "{\"type\":\"" + type + "\",\"payload\":" + payloadJson + "}";
    }

    private static String lines(String... items) {
        return String.join("\n", items) + "\n";
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json;charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        }
    }

    private record Capture(int code, String out, String err) {
    }
}
