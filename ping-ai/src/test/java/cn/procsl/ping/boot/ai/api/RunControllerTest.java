package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.core.AgentRunService;
import cn.procsl.ping.boot.ai.core.ServiceException;
import cn.procsl.ping.boot.ai.core.StreamEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:run-controller-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ping.npm.skip=true"
    }
)
@DisplayName("非交互运行 HTTP 接口")
class RunControllerTest {

    @LocalServerPort
    private int port;

    @MockitoBean
    private AgentRunService runService;

    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    @DisplayName("application/json 一次性返回聚合结果，字段为 SNAKE_CASE")
    void returnsJsonAggregate() {
        AgentRunService.RunResult result = new AgentRunService.RunResult(
            "ses_1", true, null, AgentRunService.STATUS_COMPLETED, "你好", "stop", null, null);
        when(runService.runBlocking(any(), any())).thenReturn(result);

        ResponseEntity<String> response = client().post()
            .uri("/v1/ai/runs")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.APPLICATION_JSON)
            .body(Map.of("text", "打个招呼", "continue_session", true, "auto", true))
            .retrieve()
            .toEntity(String.class);

        assertEquals(200, response.getStatusCode().value());
        assertTrue(response.getHeaders().getContentType().toString().startsWith("application/json"));
        try {
            JsonNode node = json.readTree(response.getBody());
            assertEquals("ses_1", node.get("session_id").asString());
            assertTrue(node.get("created").asBoolean());
            assertEquals("completed", node.get("status").asString());
            assertEquals("你好", node.get("text").asString());
            assertTrue(node.has("finish_reason"));
            assertEquals("stop", node.get("finish_reason").asString());
            assertFalse(node.has("exit_code"), "非 record 组件方法不应泄漏为 JSON 字段");
        } catch (RuntimeException e) {
            throw new AssertionError("JSON 解析失败: " + response.getBody(), e);
        }

        org.mockito.ArgumentCaptor<AgentRunService.RunCommand> captor =
            org.mockito.ArgumentCaptor.forClass(AgentRunService.RunCommand.class);
        org.mockito.Mockito.verify(runService).runBlocking(captor.capture(), any());
        assertEquals(Boolean.TRUE, captor.getValue().continueSession());
        assertEquals(Boolean.TRUE, captor.getValue().auto());
    }

    @Test
    @DisplayName("application/x-ndjson 逐行返回 JSON 事件")
    void streamsNdjsonLines() {
        List<StreamEvent> source = List.of(
            StreamEvent.of(AgentRunService.EVENT_STARTED, Map.of("session_id", "ses_nd")),
            StreamEvent.of("llm.text.delta", Map.of("text", "部分")),
            StreamEvent.of(AgentRunService.EVENT_FINISHED, payloadFinished("ses_nd")));
        when(runService.runStream(any())).thenReturn(Flux.fromIterable(source));

        String body = client().post()
            .uri("/v1/ai/runs")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.parseMediaType("application/x-ndjson"))
            .body(Map.of("text", "hi"))
            .retrieve()
            .body(String.class);

        assertNotNull(body);
        List<String> lines = body.lines().filter(l -> !l.isBlank()).toList();
        assertEquals(3, lines.size());
        List<String> types = new ArrayList<>();
        for (String line : lines) {
            try {
                types.add(json.readTree(line).get("type").asString());
            } catch (RuntimeException e) {
                throw new AssertionError("非合法单行 JSON: " + line, e);
            }
        }
        assertEquals(List.of("run.started", "llm.text.delta", "run.finished"), types);
    }

    @Test
    @DisplayName("text/event-stream 返回标准 SSE 帧且带事件类型")
    void streamsSseFrames() {
        List<StreamEvent> source = List.of(
            StreamEvent.of(AgentRunService.EVENT_STARTED, Map.of("session_id", "ses_sse")));
        when(runService.runStream(any())).thenReturn(Flux.fromIterable(source));

        String body = client().post()
            .uri("/v1/ai/runs")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.TEXT_EVENT_STREAM)
            .body(Map.of("text", "hi"))
            .retrieve()
            .body(String.class);

        assertNotNull(body);
        assertTrue(body.contains("event:run.started") || body.contains("event: run.started"),
            "SSE 帧应带 event 类型: " + body);
        assertTrue(body.contains("data:"), "SSE 帧应带 data: " + body);
        assertTrue(body.contains("ses_sse"));
    }

    @Test
    @DisplayName("参数错误映射 HTTP 400，会话不存在映射 404，响应体为统一错误结构")
    void mapsServiceExceptions() {
        org.mockito.Mockito.doThrow(new ServiceException(400, "INVALID_ARGUMENT", "text 不能为空"))
            .doThrow(new ServiceException(404, "SESSION_NOT_FOUND", "会话不存在: ses_missing"))
            .when(runService).runBlocking(any(), any());

        RestClientResponseException badRequest = assertThrows(RestClientResponseException.class,
            () -> client().post().uri("/v1/ai/runs")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                .body(Map.of("text", " ")).retrieve().toBodilessEntity());
        assertEquals(400, badRequest.getStatusCode().value());
        assertTrue(badRequest.getResponseBodyAsString().contains("text 不能为空"));

        RestClientResponseException missing = assertThrows(RestClientResponseException.class,
            () -> client().post().uri("/v1/ai/runs")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.APPLICATION_JSON)
                .body(Map.of("session_id", "ses_missing", "text", "hi")).retrieve().toBodilessEntity());
        assertEquals(404, missing.getStatusCode().value());
        assertTrue(missing.getResponseBodyAsString().contains("SESSION_NOT_FOUND"));

        // runStream 同步 prepare 抛错也必须在响应头提交前映射为 400/404
        org.mockito.Mockito.doThrow(new ServiceException(404, "SESSION_NOT_FOUND", "会话不存在: nope"))
            .when(runService).runStream(any());
        RestClientResponseException streamMissing = assertThrows(RestClientResponseException.class,
            () -> client().post().uri("/v1/ai/runs")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.parseMediaType("application/x-ndjson"))
                .body(Map.of("session_id", "nope", "text", "hi")).retrieve().body(String.class));
        assertEquals(404, streamMissing.getStatusCode().value());
        assertEquals(MediaType.APPLICATION_JSON, streamMissing.getResponseHeaders().getContentType());

        org.mockito.Mockito.doThrow(new IllegalArgumentException("非法权限规则"))
            .when(runService).runStream(any());
        RestClientResponseException sseBad = assertThrows(RestClientResponseException.class,
            () -> client().post().uri("/v1/ai/runs")
                .contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM)
                .body(Map.of("text", "hi")).retrieve().body(String.class));
        assertEquals(400, sseBad.getStatusCode().value());
    }

    private RestClient client() {
        return RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
    }

    private static Map<String, Object> payloadFinished(String sid) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("session_id", sid);
        map.put("status", "completed");
        return map;
    }
}
