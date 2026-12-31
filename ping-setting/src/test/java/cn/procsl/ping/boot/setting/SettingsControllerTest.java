package cn.procsl.ping.boot.setting;

import cn.procsl.ping.boot.setting.service.Settings;
import cn.procsl.ping.boot.setting.service.SettingsFactory;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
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
    classes = TestSettingApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:settings-rest-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "spring.jackson.property-naming-strategy=SNAKE_CASE"
    }
)
@DisplayName("设置 REST 接口")
class SettingsControllerTest {

    @LocalServerPort
    private int port;

    @Autowired
    private SettingsFactory factory;

    private RestClient rest;

    @BeforeEach
    void setUp() {
        rest = RestClient.builder()
            .baseUrl("http://127.0.0.1:" + port)
            .build();
    }

    private Settings prepare(String namespace) {
        Settings settings = factory.open(namespace);
        settings.registerScopes(List.of(
            new Settings.ScopeSeed("global", 0, "全局"),
            new Settings.ScopeSeed("project", 1, "项目"),
            new Settings.ScopeSeed("session", 2, "会话")));
        settings.registerDefinitions(List.of(
            new Settings.DefinitionSeed("demo.flag", "boolean", "布尔开关", false),
            new Settings.DefinitionSeed("demo.limit", "integer", "整数限制", 10)));
        return settings;
    }

    @Test
    @DisplayName("定义、作用域、值读写、生效查询与清除")
    @SuppressWarnings("unchecked")
    void restfulFlow() {
        prepare("rest_sys");

        List<Map<String, Object>> definitions = rest.get()
            .uri("/v1/ai/settings/{sys}/definitions", "rest_sys")
            .retrieve()
            .body(List.class);
        assertNotNull(definitions);
        assertEquals(2, definitions.size());
        assertTrue(definitions.stream().anyMatch(item -> "demo.flag".equals(item.get("key"))));

        List<Map<String, Object>> scopes = rest.get()
            .uri("/v1/ai/settings/{sys}/scopes", "rest_sys")
            .retrieve()
            .body(List.class);
        assertNotNull(scopes);
        assertEquals("global", scopes.get(0).get("name"));
        assertEquals(2, scopes.get(2).get("sort_order"));

        Map<String, Object> put = rest.put()
            .uri("/v1/ai/settings/{sys}/scopes/session/values/{key}?scope_id=s1",
                "rest_sys", "demo.limit")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("value", 99))
            .retrieve()
            .body(Map.class);
        assertNotNull(put);
        assertEquals(99, ((Map<String, Object>) put.get("values")).get("demo.limit"));

        Map<String, Object> patched = rest.patch()
            .uri("/v1/ai/settings/{sys}/scopes/session/values?scope_id=s1", "rest_sys")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("values", Map.of("demo.flag", true), "clear", List.of("demo.limit")))
            .retrieve()
            .body(Map.class);
        assertNotNull(patched);
        Map<String, Object> patchedValues = (Map<String, Object>) patched.get("values");
        assertEquals(true, patchedValues.get("demo.flag"));
        assertTrue(!patchedValues.containsKey("demo.limit"));

        Map<String, Object> resolved = rest.get()
            .uri("/v1/ai/settings/{sys}/resolved-values?scope=global&scope_id=&scope=project&scope_id=p1&scope=session&scope_id=s1",
                "rest_sys")
            .retrieve()
            .body(Map.class);
        assertNotNull(resolved);
        Map<String, Object> resolvedValues = (Map<String, Object>) resolved.get("values");
        assertEquals(true, resolvedValues.get("demo.flag"));
        assertEquals(10, resolvedValues.get("demo.limit"));
        assertEquals("session", ((Map<String, Object>) resolved.get("sources")).get("demo.flag"));
        assertEquals("$default", ((Map<String, Object>) resolved.get("sources")).get("demo.limit"));

        ResponseEntity<Void> deleted = rest.delete()
            .uri("/v1/ai/settings/{sys}/scopes/session/values/{key}?scope_id=s1",
                "rest_sys", "demo.flag")
            .retrieve()
            .toBodilessEntity();
        assertEquals(HttpStatus.NO_CONTENT, deleted.getStatusCode());

        Map<String, Object> values = rest.get()
            .uri("/v1/ai/settings/{sys}/scopes/session/values?scope_id=s1", "rest_sys")
            .retrieve()
            .body(Map.class);
        assertNotNull(values);
        assertTrue(((Map<String, Object>) values.get("values")).isEmpty());
    }

    @Test
    @DisplayName("注册类接口支持作用域与定义幂等注册")
    void registryPostEndpointsRegisterIdempotently() {
        String sys = "rest_register";
        List<Map<String, Object>> scopes = List.of(
            Map.of("name", "global", "sort_order", 0, "description", "全局"),
            Map.of("name", "project", "sort_order", 1, "description", "项目"));
        rest.post().uri("/v1/ai/settings/{namespace}/scopes", sys)
            .contentType(MediaType.APPLICATION_JSON).body(scopes)
            .retrieve().toBodilessEntity();
        rest.post().uri("/v1/ai/settings/{namespace}/scopes", sys)
            .contentType(MediaType.APPLICATION_JSON).body(scopes)
            .retrieve().toBodilessEntity();

        List<Map<String, Object>> defs = List.of(
            Map.of("key", "demo.limit", "value_type", "integer", "description", "上限", "default_value", 10));
        rest.post().uri("/v1/ai/settings/{namespace}/definitions", sys)
            .contentType(MediaType.APPLICATION_JSON).body(defs)
            .retrieve().toBodilessEntity();
        List<Map<String, Object>> after = rest.post().uri("/v1/ai/settings/{namespace}/definitions", sys)
            .contentType(MediaType.APPLICATION_JSON).body(defs)
            .retrieve().body(List.class);

        assertNotNull(after);
        assertEquals(1, after.size());
        assertEquals("demo.limit", after.get(0).get("key"));
    }

    @Test
    @DisplayName("Bean Validation 拦截非法请求体、空值与超长参数并返回 ParameterErrorVO")
    void beanValidationReturnsParameterErrorVo() {
        RestClientResponseException emptyList = assertThrows(
            RestClientResponseException.class,
            () -> rest.post().uri("/v1/ai/settings/{namespace}/scopes", "bean_validation")
                .contentType(MediaType.APPLICATION_JSON)
                .body(List.of())
                .retrieve().body(Map.class));
        assertEquals(400, emptyList.getStatusCode().value());
        assertTrue(emptyList.getResponseBodyAsString().contains("errors"));

        RestClientResponseException badScope = assertThrows(
            RestClientResponseException.class,
            () -> rest.post().uri("/v1/ai/settings/{namespace}/scopes", "bean_validation")
                .contentType(MediaType.APPLICATION_JSON)
                .body(List.of(Map.of("name", "BadScope", "sort_order", 0, "description", "测试")))
                .retrieve().body(Map.class));
        assertEquals(400, badScope.getStatusCode().value());
        assertTrue(badScope.getResponseBodyAsString().contains("SETTING_INVALID_SCOPE"));

        RestClientResponseException nullValue = assertThrows(
            RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/settings/{namespace}/scopes/{scope}/values/{key}?scope_id=s1",
                    "bean_validation", "global", "demo.limit")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of())
                .retrieve().body(Map.class));
        assertEquals(400, nullValue.getStatusCode().value());
        assertTrue(nullValue.getResponseBodyAsString().contains("errors"));

        RestClientResponseException missingValueBody = assertThrows(
            RestClientResponseException.class,
            () -> rest.put().uri("/v1/ai/settings/{namespace}/scopes/{scope}/values/{key}?scope_id=s1",
                    "bean_validation", "global", "demo.limit")
                .contentType(MediaType.APPLICATION_JSON)
                .body("")
                .retrieve().body(Map.class));
        assertEquals(400, missingValueBody.getStatusCode().value());
        assertTrue(missingValueBody.getResponseBodyAsString().contains("SETTING_INVALID_ARGUMENT"));

        String longScopeId = "x".repeat(300);
        RestClientResponseException longParam = assertThrows(
            RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/settings/{namespace}/scopes/{scope}/values?scope_id=" + longScopeId,
                    "bean_validation", "global")
                .retrieve().body(Map.class));
        assertEquals(400, longParam.getStatusCode().value());
        assertTrue(longParam.getResponseBodyAsString().contains("errors"));
    }

    @Test
    @DisplayName("命名空间与设置值校验错误")
    void validationErrors() {
        prepare("rest_validation");
        RestClientResponseException invalidSystem = assertThrows(
            RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/settings/{sys}/definitions", "AI")
                .retrieve().body(List.class));
        assertEquals(400, invalidSystem.getStatusCode().value());
        assertTrue(invalidSystem.getResponseBodyAsString().contains("SETTING_INVALID_NAMESPACE"));

        RestClientResponseException invalidKey = assertThrows(
            RestClientResponseException.class,
            () -> rest.put()
                .uri("/v1/ai/settings/{sys}/scopes/session/values/{key}?scope_id=s1",
                    "rest_validation", "Bad.Key")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("value", "x"))
                .retrieve().body(Map.class));
        assertEquals(400, invalidKey.getStatusCode().value());
        assertTrue(invalidKey.getResponseBodyAsString().contains("SETTING_INVALID_KEY"));

        RestClientResponseException invalidValue = assertThrows(
            RestClientResponseException.class,
            () -> rest.put()
                .uri("/v1/ai/settings/{sys}/scopes/session/values/{key}?scope_id=s1",
                    "rest_validation", "demo.limit")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("value", "not-number"))
                .retrieve().body(Map.class));
        assertEquals(400, invalidValue.getStatusCode().value());
        assertTrue(invalidValue.getResponseBodyAsString().contains("SETTING_INVALID_VALUE"));

        RestClientResponseException unknownScope = assertThrows(
            RestClientResponseException.class,
            () -> rest.get()
                .uri("/v1/ai/settings/{sys}/scopes/{scope}/values", "rest_validation", "missing")
                .retrieve().body(Map.class));
        assertEquals(404, unknownScope.getStatusCode().value());
        assertTrue(unknownScope.getResponseBodyAsString().contains("SETTING_SCOPE_UNKNOWN"));

        RestClientResponseException unknownKey = assertThrows(
            RestClientResponseException.class,
            () -> rest.put()
                .uri("/v1/ai/settings/{sys}/scopes/session/values/{key}?scope_id=s1",
                    "rest_validation", "missing.key")
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("value", "x"))
                .retrieve().body(Map.class));
        assertEquals(404, unknownKey.getStatusCode().value());
        assertTrue(unknownKey.getResponseBodyAsString().contains("SETTING_UNKNOWN"));
    }
}
