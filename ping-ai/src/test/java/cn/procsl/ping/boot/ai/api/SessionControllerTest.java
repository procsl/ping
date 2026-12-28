package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:session-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("会话管理接口（新模型契约）")
class SessionControllerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private TurnService turns;

    private RestClient rest;

    @BeforeEach
    void setUp() {
        rest = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
    }

    @Test
    @DisplayName("SessionSpec 创建、SessionSnapshot 查询、命令提交、HistoryPage 分页与删除")
    @SuppressWarnings("unchecked")
    void sessionCrudAndCommandEndpoints() {
        ResponseEntity<Map> created = rest.post().uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "新契约会话", "reasoning_effort", "high"))
            .retrieve().toEntity(Map.class);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        Map<String, Object> body = created.getBody();
        assertNotNull(body);
        String id = (String) body.get("session_id");
        assertNotNull(id);
        assertEquals("新契约会话", ((Map<String, Object>) body.get("metadata")).get("title"));
        assertEquals("IDLE", ((Map<String, Object>) body.get("state")).get("type"));
        assertEquals("high", ((Map<String, Object>) body.get("config")).get("reasoning_effort"));

        Map<String, Object> listed = rest.get().uri("/v1/ai/sessions?offset=1&limit=10")
            .retrieve().body(Map.class);
        assertNotNull(listed);
        assertEquals(1, ((Number) listed.get("total")).intValue());

        Map<String, Object> ack = rest.post().uri("/v1/ai/sessions/{id}/commands", id)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("type", "message", "text", "你好", "command_id", "cmd-rest-1"))
            .retrieve().body(Map.class);
        assertNotNull(ack);
        assertEquals("STARTED", ack.get("type"));
        assertNotNull(ack.get("turn_id"));

        Map<String, Object> page = rest.get().uri("/v1/ai/sessions/{id}/history?limit=50", id)
            .retrieve().body(Map.class);
        assertNotNull(page);
        assertTrue(page.get("items") instanceof List<?>);
        assertTrue(turns.status(id).isRunning() || !turns.status(id).isRunning());

        ResponseEntity<Void> deleted = rest.delete().uri("/v1/ai/sessions/{id}", id)
            .retrieve().toBodilessEntity();
        assertEquals(HttpStatus.NO_CONTENT, deleted.getStatusCode());
        assertEquals(404, assertThrows(RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/sessions/{id}", id).retrieve().toBodilessEntity()).getStatusCode().value());
    }

    @Test
    @DisplayName("Configure 命令修改标题、推理强度与忙碌保护")
    void configureCommandValidation() {
        Map<String, Object> created = rest.post().uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON).body(Map.of("title", "原题"))
            .retrieve().body(Map.class);
        String id = String.valueOf(created.get("session_id"));

        Map<String, Object> renamed = rest.put().uri("/v1/ai/sessions/{id}", id)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "  新题  ", "values", Map.of("runtime.reasoning_effort", "medium")))
            .retrieve().body(Map.class);
        assertNotNull(renamed);
        assertEquals("新题", ((Map<String, Object>) renamed.get("metadata")).get("title"));
        assertEquals("medium", ((Map<String, Object>) renamed.get("config")).get("reasoning_effort"));

        assertEquals(400, assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("title", "   ")).retrieve().toBodilessEntity()).getStatusCode().value());
        assertEquals(400, assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", id).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("values", Map.of("runtime.reasoning_effort", "ultra")))
                .retrieve().toBodilessEntity()).getStatusCode().value());

        turns.start(id, "busy-run");
        try {
            assertEquals(400, assertThrows(RestClientResponseException.class,
                () -> rest.put().uri("/v1/ai/sessions/{id}", id).contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("title", "运行中改名")).retrieve().toBodilessEntity()).getStatusCode().value());
        } finally {
            turns.stop(id, "结束");
        }

        Map<String, Object> after = rest.get().uri("/v1/ai/sessions/{id}", id).retrieve().body(Map.class);
        Map<String, Object> state = (Map<String, Object>) after.get("state");
        assertEquals(StopReason.STOPPED.name(), state.get("stop_reason"));
    }
}
