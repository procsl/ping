package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.core.SessionManager;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnInProgressException;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.UserMessage;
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
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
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
@DisplayName("会话管理接口")
class SessionControllerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private SessionService sessions;

    @Autowired
    private TurnService turns;

    @Autowired
    private org.springframework.ai.session.SessionRepository sessionRepository;

    @Autowired
    private org.springframework.data.jpa.repository.JpaRepository<
        cn.procsl.ping.boot.ai.domain.ModelConfig, Long> modelConfigs;

    private RestClient rest;

    @BeforeEach
    void setUp() {
        rest = RestClient.builder()
            .baseUrl("http://127.0.0.1:" + port)
            .build();
    }

    @Test
    @DisplayName("创建、查询、列表、消息、删除")
    @SuppressWarnings("unchecked")
    void sessionCrud() {
        ResponseEntity<Map> created = rest.post()
            .uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "测试会话"))
            .retrieve()
            .toEntity(Map.class);

        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        Map<String, Object> body = created.getBody();
        assertNotNull(body);
        String id = (String) body.get("id");
        assertNotNull(id);
        assertEquals("测试会话", body.get("title"));
        assertNotNull(body.get("created_at"));

        Map<String, Object> fetched = rest.get()
            .uri("/v1/ai/sessions/{id}", id)
            .retrieve()
            .body(Map.class);
        assertNotNull(fetched);
        assertEquals(id, fetched.get("id"));

        Map<String, Object> listed = rest.get()
            .uri("/v1/ai/sessions?offset=1&limit=10")
            .retrieve()
            .body(Map.class);
        assertNotNull(listed);
        assertEquals(1, ((Number) listed.get("total")).intValue());
        List<Map<String, Object>> items =
            (List<Map<String, Object>>) listed.get("items");
        assertEquals(id, items.get(0).get("id"));

        sessions.appendMessage(id, new UserMessage("你好"));
        sessions.appendMessage(id, new AssistantMessage("你好，有什么可以帮你？"));

        List<Map<String, Object>> messages = rest.get()
            .uri("/v1/ai/sessions/{id}/messages", id)
            .retrieve()
            .body(List.class);
        assertNotNull(messages);
        assertEquals(2, messages.size());
        assertEquals("user", messages.get(0).get("type"));
        assertEquals("你好", messages.get(0).get("text"));

        TurnStatus idle = turns.status(id);
        assertFalse(idle.isRunning());
        assertTrue(idle.stopReason() == null);
        TurnStatus started = turns.start(id, null);
        assertTrue(started.isRunning());
        assertThrows(TurnInProgressException.class, () -> turns.start(id, "run-2"));
        RestClientResponseException deleteRunning = assertThrows(
            RestClientResponseException.class,
            () -> rest.delete().uri("/v1/ai/sessions/{id}", id).retrieve().toBodilessEntity());
        assertEquals(409, deleteRunning.getStatusCode().value());
        TurnStatus stopped = turns.stop(id, "测试取消");
        assertFalse(stopped.isRunning());
        assertEquals(StopReason.STOPPED, stopped.stopReason());

        Map<String, Object> state = rest.get()
            .uri("/v1/ai/sessions/{id}/state", id)
            .retrieve()
            .body(Map.class);
        assertNotNull(state);
        assertEquals("IDLE", state.get("status"));
        assertEquals("STOPPED", state.get("stop_reason"));
        assertNull(state.get("pending_approval"));

        ResponseEntity<Void> deleted = rest.delete()
            .uri("/v1/ai/sessions/{id}", id)
            .retrieve()
            .toBodilessEntity();
        assertEquals(HttpStatus.NO_CONTENT, deleted.getStatusCode());

        RestClientResponseException missing = assertThrows(
            RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/sessions/{id}", id)
                .retrieve()
                .body(Map.class));
        assertEquals(404, missing.getStatusCode().value());

        RestClientResponseException nonNumeric = assertThrows(
            RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/sessions/{id}", "abc")
                .retrieve()
                .body(Map.class));
        assertEquals(404, nonNumeric.getStatusCode().value());
    }

    @Test
    @DisplayName("会话级模型覆盖与思考等级配置的读写和校验")
    void updatesModelAndReasoningConfig() {
        Map<String, Object> created = rest.post().uri("/v1/ai/sessions")
            .body(Map.of("title", "模型配置"))
            .retrieve().body(new org.springframework.core.ParameterizedTypeReference<>() {
            });
        assertNotNull(created);
        String id = String.valueOf(created.get("id"));

        cn.procsl.ping.boot.ai.domain.ModelConfig model = new cn.procsl.ping.boot.ai.domain.ModelConfig();
        model.setName("测试视觉模型");
        model.setBaseUrl("http://127.0.0.1:1");
        model.setModel("vision-test");
        model.setCreatedAt(java.time.Instant.now());
        model.setUpdatedAt(model.getCreatedAt());
        Long modelId = modelConfigs.save(model).getId();

        Map<String, Object> updated = rest.put().uri("/v1/ai/sessions/{id}", id)
            .body(Map.of("agent_id", "", "model_id", modelId, "reasoning_effort", "high"))
            .retrieve().body(new org.springframework.core.ParameterizedTypeReference<>() {
            });
        assertNotNull(updated);
        assertEquals(modelId.intValue(), ((Number) updated.get("model_id")).intValue());
        assertEquals("high", updated.get("reasoning_effort"));

        Map<String, Object> cleared = rest.put().uri("/v1/ai/sessions/{id}", id)
            .body(Map.of("model_id", "", "reasoning_effort", "default"))
            .retrieve().body(new org.springframework.core.ParameterizedTypeReference<>() {
            });
        assertNotNull(cleared);
        assertNull(cleared.get("model_id"));
        assertNull(cleared.get("reasoning_effort"));

        RestClientResponseException invalidEffort = assertThrows(
            RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", id)
                .body(Map.of("reasoning_effort", "ultra"))
                .retrieve().toBodilessEntity());
        assertEquals(400, invalidEffort.getStatusCode().value());

        RestClientResponseException missingModel = assertThrows(
            RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", id)
                .body(Map.of("model_id", 99999999))
                .retrieve().toBodilessEntity());
        assertEquals(404, missingModel.getStatusCode().value());
    }

    @Test
    @DisplayName("修改会话标题持久化、保留其它元数据与过期时间并允许运行中改名")
    void renamesSessionTitleWithValidation() {
        Map<String, Object> created = rest.post().uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "原标题"))
            .retrieve().body(Map.class);
        assertNotNull(created);
        String id = String.valueOf(created.get("id"));
        var existing = sessionRepository.findById(id);
        assertNotNull(existing);
        Map<String, Object> metadata = new java.util.LinkedHashMap<>(existing.metadata());
        metadata.put("custom_keep", "保留值");
        metadata.put(SessionManager.MODEL_ID_METADATA, "42");
        sessionRepository.save(org.springframework.ai.session.Session.builder()
            .id(id)
            .createdAt(existing.createdAt())
            .expiresAt(existing.expiresAt())
            .metadata(metadata)
            .build());

        Map<String, Object> renamed = rest.put().uri("/v1/ai/sessions/{id}", id)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "  新标题  "))
            .retrieve().body(Map.class);
        assertNotNull(renamed);
        assertEquals("新标题", renamed.get("title"));
        assertEquals(id, renamed.get("id"));
        assertEquals(existing.createdAt(), java.time.Instant.parse(String.valueOf(renamed.get("created_at"))));
        assertEquals(existing.expiresAt(), java.time.Instant.parse(String.valueOf(renamed.get("expires_at"))));

        var persisted = sessionRepository.findById(id);
        assertNotNull(persisted);
        assertEquals("保留值", persisted.metadata().get("custom_keep"));
        assertEquals("42", String.valueOf(persisted.metadata().get(SessionManager.MODEL_ID_METADATA)));

        turns.start(id, "rename-run");
        try {
            Map<String, Object> renamedWhileRunning = rest.put()
                .uri("/v1/ai/sessions/{id}", id)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("title", "运行中改名"))
                .retrieve().body(Map.class);
            assertNotNull(renamedWhileRunning);
            assertEquals("运行中改名", renamedWhileRunning.get("title"));
        } finally {
            turns.stop(id, "测试结束");
        }

        RestClientResponseException blank = assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", id)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("title", "   "))
                .retrieve().toBodilessEntity());
        assertEquals(400, blank.getStatusCode().value());

        RestClientResponseException nullTitle = assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", id)
                .contentType(MediaType.APPLICATION_JSON)
                .body("{\"title\":null}")
                .retrieve().toBodilessEntity());
        assertEquals(400, nullTitle.getStatusCode().value());

        Map<String, Object> noop = rest.put().uri("/v1/ai/sessions/{id}", id)
            .contentType(MediaType.APPLICATION_JSON)
            .body("{}")
            .retrieve().body(Map.class);
        assertNotNull(noop);
        assertEquals("运行中改名", noop.get("title"));

        sessions.appendMessage(id, new UserMessage("帮我整理季度复盘报告 重点放在研发效率"));
        Map<String, Object> generated = rest.post().uri("/v1/ai/sessions/{id}/title/generate", id)
            .retrieve().body(Map.class);
        assertNotNull(generated);
        assertEquals("帮我整理季度复盘报告 重点放在研发效率", generated.get("title"));

        RestClientResponseException tooLong = assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", id)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("title", "长".repeat(201)))
                .retrieve().toBodilessEntity());
        assertEquals(400, tooLong.getStatusCode().value());

        RestClientResponseException missing = assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", "missing-session")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("title", "合法标题"))
                .retrieve().toBodilessEntity());
        assertEquals(404, missing.getStatusCode().value());

        Map<String, Object> fetched = rest.get().uri("/v1/ai/sessions/{id}", id)
            .retrieve().body(Map.class);
        assertNotNull(fetched);
        assertEquals("帮我整理季度复盘报告 重点放在研发效率", fetched.get("title"));
    }
}
