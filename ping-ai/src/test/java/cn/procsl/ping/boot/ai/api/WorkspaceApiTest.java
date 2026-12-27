package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.channel.Dispatcher;
import cn.procsl.ping.boot.ai.channel.Exchange;
import cn.procsl.ping.boot.setting.Settings;
import cn.procsl.ping.boot.setting.SettingsFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.support.GenericApplicationContext;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:workspace-api-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("工作区 REST/WS 接口与真实 Settings 引擎持久化")
class WorkspaceApiTest {

    @LocalServerPort
    private int port;

    @Autowired
    private SettingsFactory settingsFactory;

    @Autowired
    private cn.procsl.ping.boot.ai.workspace.Workspaces workspacesBean;

    private RestClient rest;

    @BeforeEach
    void setUp() {
        rest = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
    }

    @Test
    @DisplayName("REST 与 WS 共用入口保存配置、密钥脱敏保留，创建会话绑定 workspace_id 且不可改")
    void restAndWsShareDomainEntry() {
        ResponseEntity<String> initial = rest.get().uri("/v1/ai/workspaces").retrieve().toEntity(String.class);
        assertEquals(HttpStatus.OK, initial.getStatusCode());
        assertTrue(initial.getBody().contains("local-default"));

        Map<String, Object> proxyItem = Map.of("id", "api-proxy", "name", "代理", "type", "http",
            "host", "127.0.0.1", "port", 18081, "username", "u", "password", "api-proxy-secret");
        ResponseEntity<String> savedProxy = rest.put().uri("/v1/ai/workspaces/ssh-proxies")
            .contentType(MediaType.APPLICATION_JSON).body(Map.of("items", List.of(proxyItem)))
            .retrieve().toEntity(String.class);
        assertFalse(savedProxy.getBody().contains("api-proxy-secret"), "REST 返回不得带代理密码明文");
        assertTrue(savedProxy.getBody().contains("has_password\":true")
            || savedProxy.getBody().contains("hasPassword\":true"));

        Map<String, Object> proxyNoPassword = new java.util.LinkedHashMap<>(proxyItem);
        proxyNoPassword.put("password", null);
        rest.put().uri("/v1/ai/workspaces/ssh-proxies").contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("items", List.of(proxyNoPassword))).retrieve().toBodilessEntity();
        Map<String, Object> stored = settingsFactory.open("ai")
            .values(new Settings.ScopeRef("global", "")).values();
        List<Map<String, Object>> rows = (List<Map<String, Object>>) stored.get("ssh.proxies");
        assertEquals("api-proxy-secret", rows.get(0).get("password"), "Settings 引擎内已存密钥被保留");

        Path dir = Path.of(System.getProperty("java.io.tmpdir"), "ws-api-" + System.nanoTime());
        dir.toFile().mkdirs();
        Map<String, Object> item = Map.of("id", "api-ws", "name", "接口目录", "type", "local",
            "config", Map.of("root", dir.toString()));
        rest.put().uri("/v1/ai/workspaces/definitions").contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("items", List.of(item), "defaultId", "api-ws")).retrieve().toBodilessEntity();

        ResponseEntity<Map> created = rest.post().uri("/v1/ai/sessions").contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "带工作区会话", "workspace_id", "api-ws"))
            .retrieve().toEntity(Map.class);
        assertEquals(HttpStatus.CREATED, created.getStatusCode());
        assertEquals("api-ws", created.getBody().get("workspace_id"));
        assertEquals("接口目录", created.getBody().get("workspace_name"));
        String sessionId = String.valueOf(created.getBody().get("id"));

        RestClientResponseException conflict = assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", sessionId).contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("workspace_id", "local-default")).retrieve().toBodilessEntity());
        assertEquals(400, conflict.getStatusCode().value());
        assertTrue(conflict.getResponseBodyAsString().contains("WORKSPACE_IMMUTABLE"));

        rest.delete().uri("/v1/ai/sessions/{id}", sessionId).retrieve().toBodilessEntity();

        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.getBeanFactory().registerSingleton("workspaceChannel", new WorkspaceChannel(workspacesBean));
            context.refresh();
            Dispatcher dispatcher = new Dispatcher(context, JsonMapper.builder()
                .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE).build());
            dispatcher.scanHandlers();
            List<Map<String, Object>> frames = new ArrayList<>();
            dispatcher.handle(new Exchange(new Exchange.Parameters("c1", "r1", "GET",
                "/v1/ai/workspaces", Map.of(), null), frames::add, null));
            assertEquals(1, frames.size());
            Map<?, ?> headers = (Map<?, ?>) frames.get(0).get("headers");
            assertEquals(200, ((Number) headers.get("status_code")).intValue());
        }
    }


}
