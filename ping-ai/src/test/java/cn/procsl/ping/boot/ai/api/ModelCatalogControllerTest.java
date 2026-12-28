package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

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
        "spring.datasource.url=jdbc:h2:mem:catalog-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("模型目录聚合与会话模型覆盖接口")
class ModelCatalogControllerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private JpaRepository<ModelConfig, Long> modelConfigs;

    private RestClient rest;
    private HttpServer provider;
    private final AtomicInteger richHits = new AtomicInteger();

    @BeforeEach
    void setUp() throws IOException {
        modelConfigs.deleteAll();
        richHits.set(0);
        rest = RestClient.builder().baseUrl("http://127.0.0.1:" + port).build();
        provider = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        provider.createContext("/rich/models", exchange -> {
            richHits.incrementAndGet();
            respond(exchange, 200, """
                {"object":"list","data":[
                  {
                    "id":"nvidia/nemotron-3.5-super-vl",
                    "display_name":"Nemotron 3.5 Super VL",
                    "magpie_label":"Nemotron 3.5 Super VL · NVIDIA NIM",
                    "owned_by":"nvidia",
                    "context_window":1048576,
                    "modalities":{"input":["text","image","video"],"output":["text"]},
                    "reasoning":true,
                    "reasoning_levels":["none","low","high","max"],
                    "tool_call":true,
                    "free":false
                  },
                  {"id":"plain-in-rich"}
                ]}
                """);
        });
        provider.createContext("/basic/models", exchange -> respond(exchange, 404, "{}"));
        provider.createContext("/basic/v1/models", exchange -> respond(exchange, 200, """
            {"object":"list","data":[
              {"id":"basic-1","object":"model","created":123,"owned_by":"someone"}
            ]}
            """));
        provider.start();
    }

    @AfterEach
    void tearDown() {
        if (provider != null) {
            provider.stop(0);
        }
    }

    @Test
    @DisplayName("能力元数据按需解析、基础接口不标能力、失败隔离与缓存刷新")
    @SuppressWarnings("unchecked")
    void aggregateCatalog() {
        String root = "http://127.0.0.1:" + provider.getAddress().getPort();
        Long richId = createConfig("Magpie", root + "/rich", "nvidia/nemotron-3.5-super-vl");
        Long basicId = createConfig("基础供应商", root + "/basic", "basic-1");
        createConfig("失效供应商", "http://127.0.0.1:1/unreachable", "fallback-model");

        List<Map<String, Object>> groups = rest.get()
            .uri("/v1/ai/model-configs/catalog")
            .retrieve()
            .body(List.class);
        assertNotNull(groups);
        assertEquals(3, groups.size());

        Map<String, Object> rich = groups.get(0);
        assertEquals(richId.intValue(), ((Number) rich.get("config_id")).intValue());
        assertEquals("Magpie", rich.get("provider_name"));
        assertEquals("nvidia/nemotron-3.5-super-vl", rich.get("default_model"));
        assertNull(rich.get("error"));
        List<Map<String, Object>> richModels = (List<Map<String, Object>>) rich.get("models");
        assertEquals(2, richModels.size());
        Map<String, Object> vl = richModels.get(0);
        assertEquals("Nemotron 3.5 Super VL · NVIDIA NIM", vl.get("name"));
        assertEquals(1048576L, ((Number) vl.get("context_window")).longValue());
        assertEquals(List.of("text", "image", "video"), vl.get("input_modalities"));
        assertEquals(List.of("none", "low", "high", "max"), vl.get("reasoning_efforts"));
        assertEquals(Boolean.TRUE, vl.get("tool_call"));
        assertEquals(Boolean.TRUE, vl.get("has_capability_metadata"));
        assertEquals(Boolean.FALSE,
            richModels.get(1).get("has_capability_metadata"));

        Map<String, Object> basic = groups.get(1);
        assertEquals(basicId.intValue(), ((Number) basic.get("config_id")).intValue());
        List<Map<String, Object>> basicModels = (List<Map<String, Object>>) basic.get("models");
        assertEquals(1, basicModels.size());
        assertEquals("basic-1", basicModels.get(0).get("id"));
        assertEquals(Boolean.FALSE, basicModels.get(0).get("has_capability_metadata"));
        assertNull(basicModels.get(0).get("context_window"));

        Map<String, Object> broken = groups.get(2);
        assertNotNull(broken.get("error"));
        List<Map<String, Object>> brokenModels = (List<Map<String, Object>>) broken.get("models");
        assertEquals(1, brokenModels.size());
        assertEquals("fallback-model", brokenModels.get(0).get("id"));

        assertEquals(1, richHits.get());
        rest.get().uri("/v1/ai/model-configs/catalog").retrieve().toBodilessEntity();
        assertEquals(1, richHits.get());
        rest.get().uri("/v1/ai/model-configs/catalog?refresh=true").retrieve().toBodilessEntity();
        assertEquals(2, richHits.get());
    }

    @Test
    @DisplayName("会话配置支持供应商模型名覆盖与扩展思考等级")
    void sessionModelNameOverride() {
        String root = "http://127.0.0.1:" + provider.getAddress().getPort();
        Long configId = createConfig("Magpie", root + "/rich", "nvidia/nemotron-3.5-super-vl");

        Map<String, Object> session = rest.post().uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", "模型覆盖测试"))
            .retrieve().body(Map.class);
        assertNotNull(session);
        String sessionId = String.valueOf(session.get("session_id"));

        Map<String, Object> updated = rest.put()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("values", Map.of(
                "model.default_ref", Map.of("config_id", configId, "model_name", "nvidia/nemotron-3.5-super-vl"),
                "runtime.reasoning_effort", "xhigh")))
            .retrieve().body(Map.class);
        assertNotNull(updated);
        Map<String, Object> updatedCfg = (Map<String, Object>) updated.get("config");
        assertEquals(configId.intValue(), ((Number) updatedCfg.get("model_id")).intValue());
        assertEquals("nvidia/nemotron-3.5-super-vl", updatedCfg.get("model_name"));
        assertEquals("xhigh", updatedCfg.get("reasoning_effort"));

        Map<String, Object> maxUpdated = rest.put()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("values", Map.of(
                "model.default_ref", Map.of("config_id", configId),
                "runtime.reasoning_effort", "max")))
            .retrieve().body(Map.class);
        assertNotNull(maxUpdated);
        assertEquals("max", ((Map<String, Object>) maxUpdated.get("config")).get("reasoning_effort"));

        RestClientResponseException badEffort = assertThrows(RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/sessions/{id}", sessionId)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("values", Map.of("runtime.reasoning_effort", "ultra")))
                .retrieve().toBodilessEntity());
        assertEquals(HttpStatus.BAD_REQUEST, badEffort.getStatusCode());

        Map<String, Object> cleared = rest.put()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("clear", List.of("model.default_ref", "runtime.reasoning_effort")))
            .retrieve().body(Map.class);
        assertNotNull(cleared);
        assertNull(((Map<String, Object>) cleared.get("config")).get("reasoning_effort"));
    }

    private Long createConfig(String name, String baseUrl, String model) {
        Map<String, Object> created = rest.post().uri("/v1/ai/model-configs")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("name", name, "base_url", baseUrl, "model", model))
            .retrieve().body(Map.class);
        assertNotNull(created);
        return ((Number) created.get("id")).longValue();
    }

    private static void respond(HttpExchange exchange, int status, String body) throws IOException {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }
}
