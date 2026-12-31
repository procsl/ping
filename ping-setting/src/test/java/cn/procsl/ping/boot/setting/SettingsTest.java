package cn.procsl.ping.boot.setting;

import cn.procsl.ping.boot.setting.domain.SettingException;
import cn.procsl.ping.boot.setting.service.Settings;
import cn.procsl.ping.boot.setting.service.SettingsFactory;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = TestSettingApplication.class,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:settings-engine-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("通用设置引擎")
class SettingsTest {

    @Autowired
    private SettingsFactory factory;

    private static List<Settings.ScopeSeed> scopes() {
        return List.of(
            new Settings.ScopeSeed("global", 0, "全局"),
            new Settings.ScopeSeed("project", 1, "项目"),
            new Settings.ScopeSeed("session", 2, "会话"));
    }

    private static List<Settings.DefinitionSeed> definitions() {
        return List.of(
            new Settings.DefinitionSeed("demo.flag", "boolean", "布尔开关", false),
            new Settings.DefinitionSeed("demo.limit", "integer", "整数限制", 10),
            new Settings.DefinitionSeed("demo.data", "json", "结构化数据", null));
    }

    @Test
    @DisplayName("作用域与定义注册幂等并校验 key、描述、类型与重复项")
    void registrationIsIdempotentAndValidated() {
        Settings settings = factory.open("test_idem");
        settings.registerScopes(scopes());
        settings.registerScopes(scopes());
        assertEquals(3, settings.scopes().size());
        assertEquals("global", settings.scopes().get(0).name());

        settings.registerDefinitions(definitions());
        settings.registerDefinitions(definitions());
        assertEquals(3, settings.schema().size());

        List<Settings.DefinitionSeed> updated = List.of(
            new Settings.DefinitionSeed("demo.limit", "integer", "新的说明", 20));
        settings.registerDefinitions(updated);
        settings.registerDefinitions(updated);
        Settings.DefinitionView limit = settings.schema().stream()
            .filter(item -> "demo.limit".equals(item.key()))
            .findFirst()
            .orElseThrow();
        assertEquals("新的说明", limit.description());
        assertEquals(20, limit.defaultValue());

        assertThrows(SettingException.class,
            () -> settings.registerDefinitions(List.of(
                new Settings.DefinitionSeed("Demo.Bad", "string", "非法 key", null))));
        assertThrows(SettingException.class,
            () -> settings.registerDefinitions(List.of(
                new Settings.DefinitionSeed("demo.no_desc", "string", " ", null))));
        assertThrows(SettingException.class,
            () -> settings.registerDefinitions(List.of(
                new Settings.DefinitionSeed("demo.bad_default", "integer", "错误默认值", "abc"))));
        assertThrows(SettingException.class,
            () -> settings.registerDefinitions(List.of(
                new Settings.DefinitionSeed("demo.dup", "string", "重复一", null),
                new Settings.DefinitionSeed("demo.dup", "string", "重复二", null))));
        assertThrows(SettingException.class,
            () -> settings.registerScopes(List.of(
                new Settings.ScopeSeed("Upper", 0, "非法作用域"))));
        assertThrows(SettingException.class,
            () -> settings.registerScopes(List.of(
                new Settings.ScopeSeed("a", 0, "重复"),
                new Settings.ScopeSeed("a", 1, "重复"))));
    }

    @Test
    @DisplayName("作用域继承、覆盖、清除与默认值来源")
    void effectiveInheritanceAndClear() {
        Settings settings = factory.open("test_effective");
        settings.registerScopes(scopes());
        settings.registerDefinitions(definitions());

        settings.write(new Settings.Write(new Settings.ScopeRef("global", ""),
            Map.of("demo.flag", true), List.of()));
        settings.write(new Settings.Write(new Settings.ScopeRef("project", "p1"),
            Map.of("demo.limit", 20), List.of()));
        settings.write(new Settings.Write(new Settings.ScopeRef("session", "s1"),
            Map.of("demo.limit", 30, "demo.data", Map.of("a", 1)), List.of()));

        Settings.ResolvedView view = settings.resolve(List.of(
            new Settings.ScopeRef("global", ""),
            new Settings.ScopeRef("project", "p1"),
            new Settings.ScopeRef("session", "s1")));
        assertEquals(true, view.values().get("demo.flag"));
        assertEquals("global", view.sources().get("demo.flag"));
        assertEquals(30, view.values().get("demo.limit"));
        assertEquals("session", view.sources().get("demo.limit"));
        assertEquals(Map.of("a", 1), view.values().get("demo.data"));
        assertEquals("session", view.sources().get("demo.data"));

        Settings.ResolvedView reversed = settings.resolve(List.of(
            new Settings.ScopeRef("session", "s1"),
            new Settings.ScopeRef("project", "p1"),
            new Settings.ScopeRef("global", "")));
        assertEquals(30, reversed.values().get("demo.limit"));
        assertEquals("session", reversed.sources().get("demo.limit"));

        Settings.ValuesView sessionValues = settings.values(new Settings.ScopeRef("session", "s1"));
        assertEquals(30, sessionValues.values().get("demo.limit"));
        assertFalse(sessionValues.values().containsKey("demo.flag"));

        settings.write(new Settings.Write(new Settings.ScopeRef("session", "s1"),
            Map.of(), List.of("demo.limit")));
        Settings.ResolvedView afterClear = settings.resolve(List.of(
            new Settings.ScopeRef("global", ""),
            new Settings.ScopeRef("project", "p1"),
            new Settings.ScopeRef("session", "s1")));
        assertEquals(20, afterClear.values().get("demo.limit"));
        assertEquals("project", afterClear.sources().get("demo.limit"));
        assertEquals(false, settings.values(new Settings.ScopeRef("session", "s1"))
            .values().containsKey("demo.limit"));
    }

    @Test
    @DisplayName("同一命名空间并发 open 返回同一单实例")
    void sameNamespaceReturnsSharedInstanceConcurrently() {
        assertSame(factory.open("shared_ns"), factory.open("shared_ns"));
        long distinct = java.util.stream.IntStream.range(0, 64).parallel()
            .mapToObj(i -> factory.open("shared_ns"))
            .distinct()
            .count();
        assertEquals(1, distinct);
    }

    @Test
    @DisplayName("不同系统完全隔离，命名空间严格校验")
    void namespaceIsolationAndIdentifierValidation() {
        Settings alpha = factory.open("sys_a");
        Settings beta = factory.open("sys_b");
        alpha.registerScopes(scopes());
        beta.registerScopes(scopes());
        alpha.registerDefinitions(List.of(
            new Settings.DefinitionSeed("demo.value", "string", "A 系统值", "a")));
        beta.registerDefinitions(List.of(
            new Settings.DefinitionSeed("demo.value", "string", "B 系统值", "b")));

        alpha.write(new Settings.Write(new Settings.ScopeRef("global", ""),
            Map.of("demo.value", "alpha"), List.of()));
        beta.write(new Settings.Write(new Settings.ScopeRef("global", ""),
            Map.of("demo.value", "beta"), List.of()));

        assertEquals("alpha", alpha.resolve(List.of(new Settings.ScopeRef("global", "")))
            .values().get("demo.value"));
        assertEquals("beta", beta.resolve(List.of(new Settings.ScopeRef("global", "")))
            .values().get("demo.value"));
        assertEquals(1, alpha.schema().size());
        assertEquals(1, beta.schema().size());

        assertThrows(SettingException.class, () -> factory.open("AI"));
        assertThrows(SettingException.class, () -> factory.open("a.b"));
        assertThrows(SettingException.class, () -> factory.open("1abc"));
        assertThrows(SettingException.class, () -> factory.open("a b"));
        assertThrows(SettingException.class, () -> factory.open("a/b"));
        assertTrue(factory.open("a-b_c1") != null);
    }

    @Test
    @DisplayName("写入幂等且回调在提交后触发，支持取消订阅、异常隔离与系统隔离")
    void writeIdempotencyAndCallbacks() {
        Settings settings = factory.open("test_callback");
        settings.registerScopes(scopes());
        settings.registerDefinitions(definitions());
        List<Settings.Change> changes = new ArrayList<>();
        Runnable unsubscribe = settings.subscribe(changes::add);

        Settings.ScopeRef scope = new Settings.ScopeRef("global", "");
        settings.write(new Settings.Write(scope, Map.of("demo.flag", true), List.of()));
        assertEquals(1, changes.size());
        assertEquals(java.util.Set.of("demo.flag"), changes.get(0).setKeys());
        assertTrue(changes.get(0).clearedKeys().isEmpty());

        settings.write(new Settings.Write(scope, Map.of("demo.flag", true), List.of()));
        assertEquals(1, changes.size());

        settings.write(new Settings.Write(scope, Map.of(), List.of("demo.flag")));
        assertEquals(2, changes.size());
        assertTrue(changes.get(1).setKeys().isEmpty());
        assertEquals(java.util.Set.of("demo.flag"), changes.get(1).clearedKeys());

        settings.write(new Settings.Write(scope, Map.of(), List.of("demo.flag")));
        assertEquals(2, changes.size());

        unsubscribe.run();
        settings.write(new Settings.Write(scope, Map.of("demo.limit", 5), List.of()));
        assertEquals(2, changes.size());

        AtomicInteger failed = new AtomicInteger();
        AtomicInteger received = new AtomicInteger();
        settings.subscribe(change -> {
            failed.incrementAndGet();
            throw new IllegalStateException("listener boom");
        });
        settings.subscribe(change -> received.incrementAndGet());
        settings.write(new Settings.Write(scope, Map.of("demo.limit", 6), List.of()));
        assertEquals(1, failed.get());
        assertEquals(1, received.get());

        Settings other = factory.open("test_callback_other");
        other.registerScopes(scopes());
        other.registerDefinitions(definitions());
        AtomicInteger otherReceived = new AtomicInteger();
        other.subscribe(change -> otherReceived.incrementAndGet());
        int before = received.get();
        settings.write(new Settings.Write(scope, Map.of("demo.limit", 7), List.of()));
        assertEquals(before + 1, received.get());
        assertEquals(0, otherReceived.get());
    }

    @Test
    @DisplayName("JSON 语义相同但键顺序不同时不触发更新与回调")
    void jsonIdempotencyIgnoresKeyOrder() {
        Settings settings = factory.open("test_json_idempotent");
        settings.registerScopes(scopes());
        settings.registerDefinitions(definitions());
        Settings.ScopeRef scope = new Settings.ScopeRef("global", "");
        List<Settings.Change> changes = new ArrayList<>();
        settings.subscribe(changes::add);

        Map<String, Object> first = new java.util.LinkedHashMap<>();
        first.put("a", 1);
        first.put("b", 2);
        settings.write(new Settings.Write(scope, Map.of("demo.data", first), List.of()));
        assertEquals(1, changes.size());

        Map<String, Object> reordered = new java.util.LinkedHashMap<>();
        reordered.put("b", 2);
        reordered.put("a", 1);
        settings.write(new Settings.Write(scope, Map.of("demo.data", reordered), List.of()));
        assertEquals(1, changes.size());
    }

    @Test
    @DisplayName("JSON null 写入幂等，来源标识与同名作用域可区分")
    void jsonNullIdempotencyAndDefaultSourceDistinction() {
        Settings settings = factory.open("test_json_null");
        settings.registerScopes(List.of(
            new Settings.ScopeSeed("default", 0, "名为 default 的作用域")));
        settings.registerDefinitions(definitions());
        List<Settings.Change> changes = new ArrayList<>();
        settings.subscribe(changes::add);

        Settings.ScopeRef scope = new Settings.ScopeRef("default", "");
        Map<String, Object> jsonNull = new java.util.LinkedHashMap<>();
        jsonNull.put("demo.data", null);
        settings.write(new Settings.Write(scope, jsonNull, List.of()));
        assertEquals(1, changes.size());
        settings.write(new Settings.Write(scope, jsonNull, List.of()));
        assertEquals(1, changes.size());
        assertTrue(settings.values(scope).values().containsKey("demo.data"));

        Settings.ResolvedView defaults = settings.resolve(List.of());
        assertEquals("$default", defaults.sources().get("demo.limit"));
        settings.write(new Settings.Write(scope, Map.of("demo.limit", 5), List.of()));
        Settings.ResolvedView scoped = settings.resolve(List.of(scope));
        assertEquals("default", scoped.sources().get("demo.limit"));
        assertEquals(5, scoped.values().get("demo.limit"));
    }

    @Test
    @DisplayName("类型校验、未知 key 校验、重复写入与类型变更校验")
    void valueTypesAndDefinitionChange() {
        Settings settings = factory.open("test_types");
        settings.registerScopes(scopes());
        settings.registerDefinitions(List.of(
            new Settings.DefinitionSeed("type.text", "string", "字符串", "x"),
            new Settings.DefinitionSeed("type.int", "integer", "整数", 1),
            new Settings.DefinitionSeed("type.long", "long", "长整数", 1L),
            new Settings.DefinitionSeed("type.dec", "decimal", "小数", new BigDecimal("1.5")),
            new Settings.DefinitionSeed("type.bool", "boolean", "布尔", false),
            new Settings.DefinitionSeed("type.json", "json", "JSON", Map.of("k", "v"))));

        Settings.ScopeRef scope = new Settings.ScopeRef("global", "");
        settings.write(new Settings.Write(scope, Map.of(
            "type.text", "hello",
            "type.int", 42,
            "type.long", 9_000_000_000L,
            "type.dec", new BigDecimal("0.25"),
            "type.bool", true,
            "type.json", List.of(1, "a", true)), List.of()));

        Settings.ValuesView values = settings.values(scope);
        assertEquals("hello", values.values().get("type.text"));
        assertEquals(42, values.values().get("type.int"));
        assertEquals(9_000_000_000L, values.values().get("type.long"));
        assertEquals(new BigDecimal("0.25"), values.values().get("type.dec"));
        assertEquals(true, values.values().get("type.bool"));
        assertEquals(List.of(1, "a", true), values.values().get("type.json"));

        assertThrows(SettingException.class,
            () -> settings.write(new Settings.Write(scope, Map.of("type.int", 1.5), List.of())));
        assertThrows(SettingException.class,
            () -> settings.write(new Settings.Write(scope, Map.of("type.int", "1"), List.of())));
        assertThrows(SettingException.class,
            () -> settings.write(new Settings.Write(scope, Map.of("type.bool", "true"), List.of())));
        assertThrows(SettingException.class,
            () -> settings.write(new Settings.Write(scope, Map.of("unknown.key", "x"), List.of())));
        assertThrows(SettingException.class,
            () -> settings.write(new Settings.Write(scope, Map.of("Bad.Key", "x"), List.of())));
        assertThrows(SettingException.class,
            () -> settings.write(new Settings.Write(scope,
                Map.of("type.text", "a"), List.of("type.text"))));
        java.util.Map<String, Object> nullValue = new java.util.LinkedHashMap<>();
        nullValue.put("type.text", null);
        assertThrows(SettingException.class,
            () -> settings.write(new Settings.Write(scope, nullValue, List.of())));

        assertThrows(SettingException.class,
            () -> settings.registerDefinitions(List.of(
                new Settings.DefinitionSeed("type.int", "boolean", "类型不兼容", false))));
        settings.registerDefinitions(List.of(
            new Settings.DefinitionSeed("type.int", "long", "升级为 long", 1L)));
        Settings.ResolvedView view = settings.resolve(List.of(scope));
        assertEquals(42L, view.values().get("type.int"));
    }
}
