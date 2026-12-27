package cn.procsl.ping.boot.ai.cli;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.run.AgentRunService;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import reactor.core.publisher.Flux;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:cli-transport-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ping.npm.skip=true"
    }
)
@DisplayName("CLI 统一接口与 WS/REST 双向回退")
class PingAiCliTransportTest {

    @LocalServerPort
    private int port;

    @MockitoBean
    private AgentRunService runService;

    @Test
    @DisplayName("auto 模式优先走 WebSocket 调用 /v1/ai/runs")
    void autoUsesWebSocketFirst() throws Exception {
        when(runService.runStream(any())).thenReturn(Flux.fromIterable(List.of(
            StreamEvent.of(AgentRunService.EVENT_STARTED, Map.of("session_id", "ses_ws")),
            EventMapper.textDelta("来自 WS"),
            StreamEvent.of(AgentRunService.EVENT_FINISHED, Map.of(
                "session_id", "ses_ws", "status", "completed")))));

        Capture result = run("--transport", "auto", "你好");

        assertEquals(0, result.code(), result.err());
        assertEquals("来自 WS\n", result.out());
        assertTrue(result.err().contains("ses_ws"));
        verify(runService, times(1)).runStream(any());
    }

    @Test
    @DisplayName("rest 模式遇到 503 自动回退到 WebSocket，且复用同一业务入口")
    void restFailureFallsBackToWebSocket() throws Exception {
        when(runService.runStream(any()))
            .thenThrow(new ServiceException(503, "PROVIDER_BUSY", "REST 暂不可用"))
            .thenReturn(Flux.fromIterable(List.of(
                StreamEvent.of(AgentRunService.EVENT_STARTED, Map.of("session_id", "ses_fb")),
                EventMapper.textDelta("回退成功"),
                StreamEvent.of(AgentRunService.EVENT_FINISHED, Map.of(
                    "session_id", "ses_fb", "status", "completed")))));

        Capture result = run("--transport", "rest", "测试回退");

        assertEquals(0, result.code(), result.err());
        assertEquals("回退成功\n", result.out());
        verify(runService, times(2)).runStream(any());
    }

    @Test
    @DisplayName("WS 不可用（非 WS 服务端口）时 auto 回退到 REST NDJSON；业务 400 不重复重试")
    void wsUnavailableFallsBackToRestAndBusinessErrorNotRetried() throws Exception {
        com.sun.net.httpserver.HttpServer stub = com.sun.net.httpserver.HttpServer.create(
            new java.net.InetSocketAddress("127.0.0.1", 0), 0);
        int[] runCalls = {0};
        stub.createContext("/", exchange -> {
            runCalls[0]++;
            String body = "{\"error_code\":\"INVALID_ARGUMENT\",\"error_message\":\"提示词不能为空\"}";
            if ("/v1/channel/ai".equals(exchange.getRequestURI().getPath())) {
                body = "{\"error_message\":\"not found\"}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(400, bytes.length);
            try (var out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        stub.start();
        try {
            String stubUrl = "http://127.0.0.1:" + stub.getAddress().getPort();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            ByteArrayOutputStream err = new ByteArrayOutputStream();
            Integer code = PingAiCli.entry(new String[]{
                "run", "--server", stubUrl, "--transport", "auto", "hi"
            }, new PrintStream(out, true, StandardCharsets.UTF_8),
                new PrintStream(err, true, StandardCharsets.UTF_8));

            assertEquals(2, code);
            assertEquals(2, runCalls[0], "一次 WS 握手请求 + 一次 REST 运行请求");
            assertTrue(err.toString(StandardCharsets.UTF_8).contains("提示词不能为空"));
            assertEquals(0, runServiceCalls(), "业务校验失败不应调用本地 runService");
        } finally {
            stub.stop(0);
        }
    }

    private int runServiceCalls() {
        org.mockito.MockingDetails details = org.mockito.Mockito.mockingDetails(runService);
        return (int) details.getInvocations().size();
    }

    private Capture run(String... extra) {
        String[] args = new String[extra.length + 3];
        args[0] = "run";
        args[1] = "--server";
        args[2] = "http://127.0.0.1:" + port;
        System.arraycopy(extra, 0, args, 3, extra.length);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Integer code = PingAiCli.entry(args, new PrintStream(out, true, StandardCharsets.UTF_8),
            new PrintStream(err, true, StandardCharsets.UTF_8));
        return new Capture(code == null ? -1 : code,
            out.toString(StandardCharsets.UTF_8), err.toString(StandardCharsets.UTF_8));
    }

    private record Capture(int code, String out, String err) {
    }
}
