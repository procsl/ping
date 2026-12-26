package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.model.ProviderModelService;

import cn.procsl.ping.boot.ai.domain.ModelConfig;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("供应商模型目录缓存与能力查询")
class ProviderModelServiceTest {

    private HttpServer server;

    @AfterEach
    void tearDown() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("refresh=true 写入能力缓存，配置 updatedAt 变化后缓存失效")
    void refreshPopulatesCacheAndChecksConfigVersion() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/models", exchange -> {
            byte[] body = "{\"data\":[{\"id\":\"m1\",\"modalities\":{\"input\":[\"text\",\"IMAGE\"]}}]}"
                .getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.start();

        ModelConfig config = new ModelConfig();
        config.setId(7L);
        config.setName("p");
        config.setBaseUrl("http://127.0.0.1:" + server.getAddress().getPort());
        config.setModel("m1");
        Instant updatedAt = Instant.now();
        config.setUpdatedAt(updatedAt);

        ModelConfigService models = mock(ModelConfigService.class);
        when(models.findAll()).thenReturn(List.of(config));
        when(models.findOrNull(7L)).thenAnswer(inv -> config);

        ProviderModelService service = new ProviderModelService(models, new JsonMapper());
        assertNull(service.cachedInputModalities(7L, "m1"));

        service.catalog(true);
        assertEquals(List.of("text", "image"), service.cachedInputModalities(7L, "m1"));

        config.setUpdatedAt(updatedAt.plusSeconds(1));
        assertNull(service.cachedInputModalities(7L, "m1"));
    }
}
