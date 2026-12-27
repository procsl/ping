package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.channel.Dispatcher;
import cn.procsl.ping.boot.ai.channel.Exchange;
import cn.procsl.ping.boot.ai.run.AgentRunService;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestClient;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:unified-transport-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ping.npm.skip=true"
    }
)
@DisplayName("REST 与 WebSocket 聚合接口契约")
class UnifiedTransportParityTest {

    @LocalServerPort
    private int port;

    @Autowired
    private Dispatcher dispatcher;

    @Autowired
    private JsonMapper json;

    @MockitoBean
    private AgentRunService runService;

    @Test
    @DisplayName("会话 CRUD、fork 创建、状态与消息查询在 REST 和 WS 返回同一结构")
    void sessionOperationsHaveIdenticalWireShapes() throws Exception {
        JsonNode restCreated = restPost("/v1/ai/sessions", "{\"title\":\"契约一致\"}");
        String sessionId = restCreated.path("id").asString();
        assertFalse(sessionId.isBlank());

        JsonNode wsCreated = callUnary("c1", "POST", "/v1/ai/sessions", "{\"title\":\"WS 会话\"}");
        String wsId = wsCreated.path("id").asString();

        List<Map<String, Object>> frames = new ArrayList<>();
        invoke("l1", "GET", "/v1/ai/sessions?offset=1&limit=10", null, frames);
        JsonNode wsList = wireBody(frames.get(0).get("body"));
        assertTrue(wsList.path("items").isArray() && wsList.path("items").size() >= 2);

        assertEquals(json.writeValueAsString(restGet("/v1/ai/sessions/" + sessionId)),
            json.writeValueAsString(callUnary("g1", "GET", "/v1/ai/sessions/" + sessionId, null)));

        JsonNode restState = restGet("/v1/ai/sessions/" + sessionId);
        assertEquals("IDLE", restState.path("status").asString());
        assertTrue(restState.has("pending_approval"));

        JsonNode restUpdated = restPut("/v1/ai/sessions/" + sessionId, "{\"title\":\"改名后\"}");
        JsonNode wsUpdated = callUnary("u1", "PUT", "/v1/ai/sessions/" + wsId, "{\"title\":\"改名后\"}");
        assertEquals("改名后", restUpdated.path("title").asString());
        assertEquals("改名后", wsUpdated.path("title").asString());

        JsonNode cancelled = restPut("/v1/ai/sessions/" + sessionId, "{\"cancel\":true}");
        assertEquals("IDLE", cancelled.path("status").asString());
        JsonNode wsCancelled = callUnary("uc1", "PUT", "/v1/ai/sessions/" + sessionId, "{\"cancel\":true}");
        assertEquals(json.writeValueAsString(cancelled.path("status")),
            json.writeValueAsString(wsCancelled.path("status")));

        JsonNode restFork = restPost("/v1/ai/sessions",
            "{\"source_session_id\":\"" + sessionId + "\"}");
        JsonNode wsFork = callUnary("f1", "POST", "/v1/ai/sessions",
            "{\"source_session_id\":\"" + sessionId + "\"}");
        assertNotEquals(sessionId, restFork.path("id").asString());
        assertNotEquals(sessionId, wsFork.path("id").asString());
        assertTrue(restFork.path("title").asString().contains("分支"));
        assertTrue(wsFork.path("title").asString().contains("分支"));

        assertEquals(json.writeValueAsString(restGet("/v1/ai/sessions/" + sessionId + "/messages")),
            json.writeValueAsString(callUnary("m1", "GET", "/v1/ai/sessions/" + sessionId + "/messages", null)));

        JsonNode restRuntime = restGet("/v1/ai/sessions/" + sessionId + "?projection=runtime");
        JsonNode wsRuntime = callUnary("rt1", "GET",
            "/v1/ai/sessions/" + sessionId + "?projection=runtime", null);
        assertEquals("IDLE", wsRuntime.path("status").asString());
        assertTrue(wsRuntime.path("model_id").isNull());
        assertEquals(json.writeValueAsString(restRuntime), json.writeValueAsString(wsRuntime));

        assertEquals(json.writeValueAsString(restGet("/v1/ai/sessions/" + sessionId + "/messages?view=pending")),
            json.writeValueAsString(callUnary("vp1", "GET",
                "/v1/ai/sessions/" + sessionId + "/messages?view=pending", null)));
        assertEquals(json.writeValueAsString(restPatch("/v1/ai/sessions/" + sessionId + "/messages", "{\"ordered_ids\":[]}")),
            json.writeValueAsString(callUnary("mo1", "PATCH", "/v1/ai/sessions/" + sessionId + "/messages", "{\"ordered_ids\":[]}")));

        callUnary("d1", "DELETE", "/v1/ai/sessions/" + sessionId, null);
        callUnary("d2", "DELETE", "/v1/ai/sessions/" + wsId, null);
        assertEquals(404, restStatus("/v1/ai/sessions/" + sessionId));
    }

    @Test
    @DisplayName("消息状态修改/删除端点 REST 与 WS 一致，非法状态返回 400")
    void messageStatusEndpointsMatch() {
        String id = restPost("/v1/ai/sessions", "{\"title\":\"消息接口\"}").path("id").asString();
        try {
            assertEquals(json.writeValueAsString(restDeleteMessages("/v1/ai/sessions/" + id + "/messages/noop")),
                json.writeValueAsString(callUnary("rm1", "DELETE", "/v1/ai/sessions/" + id + "/messages/noop", null)));
            assertEquals(400, restPatchStatus("/v1/ai/sessions/" + id + "/messages/noop", "{\"status\":\"bad\"}"));
            List<Map<String, Object>> badStatus = new ArrayList<>();
            invoke("bm1", "PATCH", "/v1/ai/sessions/" + id + "/messages/noop", "{\"status\":\"bad\"}", badStatus);
            assertEquals(400, ((Map<?, ?>) badStatus.get(0).get("headers")).get("status_code"));
        } finally {
            callUnary("end", "DELETE", "/v1/ai/sessions/" + id, null);
        }
    }

    @Test
    @DisplayName("已聚合删除的 /branch、/inbox、/resume 不再暴露")
    void legacyEndpointsRemoved() {
        String id = restPost("/v1/ai/sessions", "{\"title\":\"旧接口\"}").path("id").asString();
        try {
            assertEquals(404, restPostStatus("/v1/ai/sessions/" + id + "/branch", "{}"));
            assertEquals(404, restStatus("/v1/ai/sessions/" + id + "/inbox"));
            assertEquals(404, restPostStatus("/v1/ai/sessions/" + id + "/resume", "{\"offset\":0}"));
            assertEquals(404, restPostStatus("/v1/ai/sessions/" + id + "/decisions", "{}"));
            assertEquals(404, restPostStatus("/v1/ai/sessions/" + id + "/cancel", "{}"));
            assertEquals(404, restPostStatus("/v1/ai/sessions/" + id + "/rewind", "{}"));
            assertEquals(404, restPostStatus("/v1/ai/sessions/" + id + "/title/generate", "{}"));
            assertEquals(404, restStatus("/v1/ai/sessions/" + id + "/state"));

            for (String path : List.of("/v1/ai/sessions/" + id + "/branch",
                    "/v1/ai/sessions/" + id + "/resume")) {
                List<Map<String, Object>> wsFrames = new ArrayList<>();
                invoke("gone", "POST", path, "{}", wsFrames);
                assertEquals(404, ((Map<?, ?>) wsFrames.get(0).get("headers")).get("status_code"));
            }
            List<Map<String, Object>> wsInbox = new ArrayList<>();
            invoke("gone-inbox", "GET", "/v1/ai/sessions/" + id + "/inbox", null, wsInbox);
            assertEquals(404, ((Map<?, ?>) wsInbox.get(0).get("headers")).get("status_code"));
        } finally {
            callUnary("end2", "DELETE", "/v1/ai/sessions/" + id, null);
        }
    }

    @Test
    @DisplayName("审批作为消息发送在 /messages 上校验一致，RunChannel 与 RunController 共用业务")
    void decisionErrorsAndRunStreamMatch() {
        String id = restPost("/v1/ai/sessions", "{\"title\":\"校验\"}").path("id").asString();
        try {
            List<Map<String, Object>> wsNoQuestion = new ArrayList<>();
            invoke("q1", "POST", "/v1/ai/sessions/" + id + "/messages", "{\"approval\":{}}", wsNoQuestion);
            assertEquals(400, ((Map<?, ?>) wsNoQuestion.get(0).get("headers")).get("status_code"));
            assertEquals(400, restPostStatus("/v1/ai/sessions/" + id + "/messages", "{\"approval\":{}}"));
            assertEquals(400, restPostStatus("/v1/ai/sessions/" + id + "/messages",
                "{\"text\":\"混发\",\"approval\":{\"question_id\":\"q\",\"decisions\":[]}}"));
        } finally {
            callUnary("end3", "DELETE", "/v1/ai/sessions/" + id, null);
        }

        List<StreamEvent> events = List.of(
            StreamEvent.of(AgentRunService.EVENT_STARTED, Map.of("session_id", "ses_run")),
            EventMapper.textDelta("你好"),
            StreamEvent.of(AgentRunService.EVENT_FINISHED, Map.of(
                "session_id", "ses_run", "status", "completed")));
        when(runService.runStream(any())).thenReturn(Flux.fromIterable(events));

        String ndjson = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().post()
            .uri("/v1/ai/runs")
            .contentType(MediaType.APPLICATION_JSON)
            .accept(MediaType.parseMediaType("application/x-ndjson"))
            .body("{\"text\":\"hi\"}")
            .retrieve().body(String.class);
        assertEquals(3, ndjson.lines().filter(l -> !l.isBlank()).count());

        List<Map<String, Object>> wsFrames = new ArrayList<>();
        invoke("run-ws", "POST", "/v1/ai/runs", "{\"text\":\"hi\"}", wsFrames);
        assertEquals(4, wsFrames.size());
        assertEquals("run.started", wireBody(wsFrames.get(0).get("body")).path("type").asString());
        assertEquals(true, ((Map<?, ?>) wsFrames.get(3).get("headers")).get("is_final"));
        org.mockito.Mockito.verify(runService, org.mockito.Mockito.times(2)).runStream(any());
    }

    private JsonNode restPost(String path, String body) {
        String raw = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().post()
            .uri(path).contentType(MediaType.APPLICATION_JSON).body(body)
            .retrieve().body(String.class);
        return json.readTree(raw);
    }

    private JsonNode restGet(String path) {
        String raw = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().get()
            .uri(path).retrieve().body(String.class);
        return json.readTree(raw);
    }

    private JsonNode restPut(String path, String body) {
        String raw = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().put()
            .uri(path).contentType(MediaType.APPLICATION_JSON).body(body)
            .retrieve().body(String.class);
        return json.readTree(raw);
    }

    private JsonNode restPatch(String path, String body) {
        String raw = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().patch()
            .uri(path).contentType(MediaType.APPLICATION_JSON).body(body)
            .retrieve().body(String.class);
        return json.readTree(raw);
    }

    private JsonNode restDeleteMessages(String path) {
        String raw = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().delete()
            .uri(path).retrieve().body(String.class);
        return json.readTree(raw);
    }

    private int restStatus(String path) {
        return RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().get()
            .uri(path).exchange((req, res) -> res.getStatusCode().value());
    }

    private int restPostStatus(String path, String body) {
        return RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().post()
            .uri(path).contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM).body(body)
            .exchange((req, res) -> res.getStatusCode().value());
    }

    private int restPatchStatus(String path, String body) {
        return RestClient.builder().baseUrl("http://127.0.0.1:" + port).build().patch()
            .uri(path).contentType(MediaType.APPLICATION_JSON).accept(MediaType.TEXT_EVENT_STREAM).body(body)
            .exchange((req, res) -> res.getStatusCode().value());
    }

    private JsonNode callUnary(String id, String method, String path, String body) {
        List<Map<String, Object>> frames = new ArrayList<>();
        invoke(id, method, path, body, frames);
        assertEquals(1, frames.size(), () -> "非预期帧数: " + frames);
        Map<?, ?> headers = (Map<?, ?>) frames.get(0).get("headers");
        assertEquals(200, headers.get("status_code"), () -> String.valueOf(frames.get(0).get("body")));
        assertEquals(true, headers.get("is_final"));
        return wireBody(frames.get(0).get("body"));
    }

    private JsonNode wireBody(Object body) {
        return json.readTree(json.writeValueAsString(body));
    }

    private void invoke(String id, String method, String path, String body,
                        List<Map<String, Object>> frames) {
        JsonNode node = body == null ? null : json.readTree(body);
        dispatcher.handle(new Exchange(
            new Exchange.Parameters("test-ws", id, method, path, Map.of(), node),
            frames::add, null));
    }
}
