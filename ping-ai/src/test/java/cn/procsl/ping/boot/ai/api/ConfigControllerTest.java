package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:config-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("模型与 Agent 配置接口")
class ConfigControllerTest {

    @LocalServerPort
    private int port;

    private RestClient rest;

    @BeforeEach
    void setUp() {
        rest = RestClient.builder()
            .baseUrl("http://127.0.0.1:" + port)
            .build();
    }

    @Test
    @DisplayName("模型与 Agent 配置 CRUD、默认 Agent 与会话绑定")
    @SuppressWarnings("unchecked")
    void configFlow() {
        ResponseEntity<Map> createdModel = rest.post()
            .uri("/v1/ai/model-configs")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of(
                "name", "本地模型",
                "base_url", "http://127.0.0.1:3425",
                "api_key", "secret-key-1234",
                "model", "test-model",
                "temperature", 0.3))
            .retrieve()
            .toEntity(Map.class);
        assertEquals(HttpStatus.CREATED, createdModel.getStatusCode());
        Map<String, Object> model = createdModel.getBody();
        assertNotNull(model);
        Number modelId = (Number) model.get("id");
        assertNotNull(modelId);
        assertEquals("****1234", model.get("api_key_masked"));
        assertEquals(true, model.get("has_api_key"));
        assertEquals(0.3, ((Number) model.get("temperature")).doubleValue(), 0.0001);

        Map<String, Object> updatedModel = rest.put()
            .uri("/v1/ai/model-configs/{id}", modelId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of(
                "name", "本地模型-改",
                "base_url", "http://127.0.0.1:3425",
                "api_key", "",
                "model", "test-model",
                "temperature", 0.7))
            .retrieve()
            .body(Map.class);
        assertNotNull(updatedModel);
        assertEquals("本地模型-改", updatedModel.get("name"));
        assertEquals("****1234", updatedModel.get("api_key_masked"));
        assertEquals(true, updatedModel.get("has_api_key"));

        List<Map<String, Object>> models = rest.get()
            .uri("/v1/ai/model-configs")
            .retrieve()
            .body(List.class);
        assertNotNull(models);
        assertTrue(models.stream().anyMatch(item ->
            ((Number) item.get("id")).longValue() == modelId.longValue()));

        ResponseEntity<Map> createdAgent = rest.post()
            .uri("/v1/ai/agent-configs")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of(
                "name", "代码助手",
                "avatar", "😀",
                "system_prompt", "你是代码助手",
                "model_id", modelId))
            .retrieve()
            .toEntity(Map.class);
        assertEquals(HttpStatus.CREATED, createdAgent.getStatusCode());
        Map<String, Object> agent = createdAgent.getBody();
        assertNotNull(agent);
        Number agentId = (Number) agent.get("id");
        assertEquals("😀", agent.get("avatar"));
        assertEquals("你是代码助手", agent.get("system_prompt"));
        assertEquals(modelId.longValue(), ((Number) agent.get("model_id")).longValue());

        Map<String, Object> secondAgent = rest.post()
            .uri("/v1/ai/agent-configs")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of(
                "name", "写作助手",
                "avatar", "https://example.com/avatar.png",
                "system_prompt", "你是写作助手",
                "model_id", modelId))
            .retrieve()
            .body(Map.class);
        assertNotNull(secondAgent);
        Number secondAgentId = (Number) secondAgent.get("id");

        rest.put()
            .uri("/v1/ai/settings/ai/scopes/global/values/agent.default_id")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("value", secondAgentId))
            .retrieve()
            .body(Map.class);

        RestClientResponseException modelInUse = assertThrows(
            RestClientResponseException.class,
            () -> rest.delete().uri("/v1/ai/model-configs/{id}", modelId)
                .retrieve().toBodilessEntity());
        assertEquals(409, modelInUse.getStatusCode().value());
        assertTrue(modelInUse.getResponseBodyAsString().contains("MODEL_IN_USE"));

        ResponseEntity<Map> session = rest.post()
            .uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "绑定 Agent", "agent_id", secondAgentId))
            .retrieve()
            .toEntity(Map.class);
        assertEquals(HttpStatus.CREATED, session.getStatusCode());
        assertNotNull(session.getBody());
        assertEquals(secondAgentId.longValue(),
            ((Number) session.getBody().get("agent_id")).longValue());

        Map<String, Object> defaultSession = rest.post()
            .uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "默认 Agent"))
            .retrieve()
            .body(Map.class);
        assertNotNull(defaultSession);
        assertEquals(secondAgentId.longValue(),
            ((Number) defaultSession.get("agent_id")).longValue());

        Map<String, Object> globalValues = rest.get()
            .uri("/v1/ai/settings/ai/scopes/global/values")
            .retrieve()
            .body(Map.class);
        assertNotNull(globalValues);
        assertEquals(secondAgentId.longValue(),
            ((Number) ((Map<String, Object>) globalValues.get("values"))
                .get("agent.default_id")).longValue());

        rest.put()
            .uri("/v1/ai/settings/ai/scopes/global/values/agent.default_id")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("value", agentId))
            .retrieve()
            .body(Map.class);
        Map<String, Object> switchedSession = rest.post()
            .uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "切换后的默认 Agent"))
            .retrieve()
            .body(Map.class);
        assertNotNull(switchedSession);
        assertEquals(agentId.longValue(),
            ((Number) switchedSession.get("agent_id")).longValue());

        RestClientResponseException missingAgent = assertThrows(
            RestClientResponseException.class,
            () -> rest.post().uri("/v1/ai/sessions")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("title", "无效 Agent", "agent_id", 999999))
                .retrieve().body(Map.class));
        assertEquals(404, missingAgent.getStatusCode().value());
        assertTrue(missingAgent.getResponseBodyAsString().contains("AGENT_NOT_FOUND"));

        rest.delete().uri("/v1/ai/agent-configs/{id}", secondAgentId)
            .retrieve().toBodilessEntity();
        Map<String, Object> remaining = rest.get()
            .uri("/v1/ai/agent-configs/{id}", agentId)
            .retrieve()
            .body(Map.class);
        assertNotNull(remaining);

        rest.delete().uri("/v1/ai/agent-configs/{id}", agentId)
            .retrieve().toBodilessEntity();
        ResponseEntity<Void> deletedModel = rest.delete()
            .uri("/v1/ai/model-configs/{id}", modelId)
            .retrieve()
            .toBodilessEntity();
        assertEquals(HttpStatus.NO_CONTENT, deletedModel.getStatusCode());

        RestClientResponseException missingModel = assertThrows(
            RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/model-configs/{id}", modelId)
                .retrieve().body(Map.class));
        assertEquals(404, missingModel.getStatusCode().value());
        assertFalse(missingModel.getResponseBodyAsString().isBlank());
    }
}
