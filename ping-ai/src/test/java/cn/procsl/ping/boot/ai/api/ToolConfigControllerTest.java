package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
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
        "spring.datasource.url=jdbc:h2:mem:tool-config-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("全局与按会话工具确认配置")
class ToolConfigControllerTest {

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
    @DisplayName("工具列表、全局开关与会话覆盖")
    @SuppressWarnings("unchecked")
    void toolConfirmationFlow() {
        List<Map<String, Object>> initial = rest.get()
            .uri("/v1/ai/tool-configs")
            .retrieve()
            .body(List.class);
        assertNotNull(initial);
        List<String> toolNames = initial.stream()
            .map(item -> String.valueOf(item.get("name")))
            .toList();
        assertTrue(toolNames.containsAll(List.of("read", "write", "shell", "glob", "grep")));
        assertTrue(toolNames.stream().noneMatch("getCurrentTime"::equals));
        Map<String, Object> writeTool = initial.stream()
            .filter(item -> "write".equals(item.get("name")))
            .findFirst()
            .orElseThrow();
        assertEquals(true, writeTool.get("default_requires_confirmation"));
        assertEquals(true, writeTool.get("requires_confirmation"));
        assertNotNull(writeTool.get("description"));

        List<Map<String, Object>> updated = rest.put()
            .uri("/v1/ai/tool-configs")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("tools", Map.of("write", false)))
            .retrieve()
            .body(List.class);
        assertNotNull(updated);
        assertEquals(false, updated.stream()
            .filter(item -> "write".equals(item.get("name")))
            .findFirst()
            .orElseThrow()
            .get("requires_confirmation"));

        RestClientResponseException unknownTool = assertThrows(
            RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/tool-configs")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("tools", Map.of("notExistsTool", true)))
                .retrieve().body(Map.class));
        assertEquals(400, unknownTool.getStatusCode().value());

        Map<String, Object> session = rest.post()
            .uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "工具配置会话"))
            .retrieve()
            .body(Map.class);
        assertNotNull(session);
        String sessionId = (String) session.get("session_id");

        Map<String, Object> config = rest.get()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .retrieve()
            .body(Map.class);
        assertNotNull(config);
        Map<String, Object> confirmations =
            (Map<String, Object>) ((Map<String, Object>) config.get("config")).get("tool_confirmations");
        assertEquals(false, confirmations.get("write"));

        Map<String, Object> updatedConfig = rest.put()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("values", Map.of("tools.confirmations", Map.of("write", true))))
            .retrieve()
            .body(Map.class);
        assertNotNull(updatedConfig);
        Map<String, Object> updatedConfirmations =
            (Map<String, Object>) ((Map<String, Object>) updatedConfig.get("config")).get("tool_confirmations");
        assertEquals(true, updatedConfirmations.get("write"));

        Map<String, Object> reread = rest.get()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .retrieve()
            .body(Map.class);
        assertNotNull(reread);
        Map<String, Object> rereadConfig = (Map<String, Object>) ((Map<String, Object>) reread.get("config"))
            .get("tool_confirmations");
        assertEquals(true, rereadConfig.get("write"));
    }
}
