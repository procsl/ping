package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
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

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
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
        "spring.datasource.url=jdbc:h2:mem:provider-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("供应商模型列表查询接口")
class ProviderModelControllerTest {

    private static final String AUTH = "Bearer test-key";

    @LocalServerPort
    private int port;

    private RestClient rest;
    private HttpServer provider;
    private final java.util.concurrent.atomic.AtomicReference<String> publicEndpointAuth =
        new java.util.concurrent.atomic.AtomicReference<>();

    @BeforeEach
    void setUp() throws IOException {
        rest = RestClient.builder()
            .baseUrl("http://127.0.0.1:" + port)
            .build();
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/models", exchange -> {
            if (!AUTH.equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                respond(exchange, 401, "{\"error\":\"unauthorized\"}");
                return;
            }
            respond(exchange, 200, """
                {"object":"list","data":[
                  {"id":"model-a","display_name":"Model A"},
                  {"id":"model-b"}
                ]}
                """);
        });
        provider.createContext("/public/v1/models", exchange -> {
            publicEndpointAuth.set(exchange.getRequestHeaders().getFirst("Authorization"));
            respond(exchange, 200, "{\"data\":[{\"id\":\"model-public\"}]}");
        });
        provider.createContext("/alt/v1/models", exchange ->
            respond(exchange, 200, "{\"data\":[{\"id\":\"model-alt\"}]}"));
        provider.start();
    }

    @AfterEach
    void tearDown() {
        if (provider != null) {
            provider.stop(0);
        }
    }

    @Test
    @DisplayName("草稿配置拉取供应商模型列表、已保存配置刷新与 /v1/models 回退")
    @SuppressWarnings("unchecked")
    void fetchProviderModels() {
        String baseUrl = "http://127.0.0.1:" + provider.getAddress().getPort();

        ResponseEntity<List> draft = rest.post()
            .uri("/v1/ai/model-configs/models")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("base_url", baseUrl, "api_key", "test-key"))
            .retrieve()
            .toEntity(List.class);
        assertEquals(HttpStatus.OK, draft.getStatusCode());
        List<Map<String, Object>> models = draft.getBody();
        assertNotNull(models);
        assertEquals(2, models.size());
        assertEquals("model-a", models.get(0).get("id"));
        assertEquals("Model A", models.get(0).get("name"));
        assertEquals("model-b", models.get(1).get("id"));
        assertEquals("model-b", models.get(1).get("name"));

        Map<String, Object> created = rest.post()
            .uri("/v1/ai/model-configs")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of(
                "name", "供应商模型",
                "base_url", baseUrl,
                "api_key", "test-key",
                "model", "model-a"))
            .retrieve()
            .body(Map.class);
        assertNotNull(created);
        Number id = (Number) created.get("id");

        ResponseEntity<List> saved = rest.get()
            .uri("/v1/ai/model-configs/{id}/models", id)
            .retrieve()
            .toEntity(List.class);
        assertEquals(HttpStatus.OK, saved.getStatusCode());
        assertEquals(2, saved.getBody().size());

        ResponseEntity<List> reuseKey = rest.post()
            .uri("/v1/ai/model-configs/models")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("base_url", baseUrl, "api_key", "", "config_id", id))
            .retrieve()
            .toEntity(List.class);
        assertEquals(2, reuseKey.getBody().size());

        publicEndpointAuth.set("sentinel");
        ResponseEntity<List> crossUrl = rest.post()
            .uri("/v1/ai/model-configs/models")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("base_url", baseUrl + "/public/", "api_key", "", "config_id", id))
            .retrieve()
            .toEntity(List.class);
        assertEquals(HttpStatus.OK, crossUrl.getStatusCode());
        org.junit.jupiter.api.Assertions.assertNull(publicEndpointAuth.get(),
            "跨 base_url 且未提供 api_key 时不得携带已保存的凭据");

        List<Map<String, Object>> fallback = rest.post()
            .uri("/v1/ai/model-configs/models")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("base_url", baseUrl + "/alt", "api_key", "any"))
            .retrieve()
            .body(List.class);
        assertNotNull(fallback);
        assertEquals(1, fallback.size());
        assertEquals("model-alt", fallback.get(0).get("id"));

        RestClientResponseException unauthorized = assertThrows(
            RestClientResponseException.class,
            () -> rest.post().uri("/v1/ai/model-configs/models")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("base_url", baseUrl, "api_key", "wrong-key"))
                .retrieve().body(List.class));
        assertEquals(502, unauthorized.getStatusCode().value());
        assertTrue(unauthorized.getResponseBodyAsString().contains("PROVIDER_ERROR"));
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream output = exchange.getResponseBody()) {
            output.write(bytes);
        }
    }
}
