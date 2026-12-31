package cn.procsl.ping.boot.setting.service;

import java.util.Collections;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class Settings {

    private final String namespace;
    private final SettingRegistrar registrar;
    private final SettingResolver resolver;
    private final SettingWriter writer;
    private final SettingChangeNotifier notifier;

    Settings(String namespace, SettingRegistrar registrar, SettingResolver resolver,
             SettingWriter writer, SettingChangeNotifier notifier) {
        this.namespace = namespace;
        this.registrar = registrar;
        this.resolver = resolver;
        this.writer = writer;
        this.notifier = notifier;
    }

    public List<DefinitionView> schema() {
        return resolver.schema();
    }

    public List<ScopeView> scopes() {
        return resolver.scopes();
    }

    public ResolvedView resolve(List<ScopeRef> scopes) {
        return resolver.resolve(scopes);
    }

    public ValuesView values(ScopeRef scope) {
        return resolver.values(scope);
    }

    public ResolvedView write(Write write) {
        ScopeRef scope = writer.write(write);
        return resolver.resolve(List.of(scope));
    }

    public void registerScopes(List<ScopeSeed> seeds) {
        registrar.registerScopes(seeds);
    }

    public void registerDefinitions(List<DefinitionSeed> seeds) {
        registrar.registerDefinitions(seeds);
    }

    public Runnable subscribe(ChangeListener listener) {
        return notifier.subscribe(namespace, listener);
    }

    static SettingException invalid(String code, String message) {
        return new SettingException(code, message);
    }

    public record ScopeRef(String name, String id) {
    }

    public record Write(ScopeRef scope, Map<String, Object> values, List<String> clear) {
        public Write {
            values = values == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(values));
            clear = clear == null ? List.of()
                : Collections.unmodifiableList(new ArrayList<>(clear));
        }
    }

    public record ResolvedView(Map<String, Object> values, Map<String, String> sources) {
    }

    public record ValuesView(ScopeRef scope, Map<String, Object> values) {
    }

    public record ScopeView(String name, int sortOrder, String description) {
    }

    public record DefinitionView(String key, String valueType, String description, Object defaultValue) {
    }

    public record ScopeSeed(String name, int sortOrder, String description) {
    }

    public record DefinitionSeed(String key, String valueType, String description, Object defaultValue) {
    }

    public record Change(ScopeRef scope, Set<String> setKeys, Set<String> clearedKeys) {
    }

    @FunctionalInterface
    public interface ChangeListener {
        void changed(Change change);
    }

    public enum ValueType {
        STRING, INTEGER, LONG, DECIMAL, BOOLEAN, JSON;

        static ValueType parse(String value) {
            if (value == null || value.isBlank()) {
                throw invalid("SETTING_INVALID_TYPE", "设置项类型不能为空");
            }
            try {
                return ValueType.valueOf(value.trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw invalid("SETTING_INVALID_TYPE",
                    "不支持的设置项类型: " + value + "（可选 string/integer/long/decimal/boolean/json）");
            }
        }
    }

    public static class SettingException extends RuntimeException {

        private final String code;
        private final int statusCode;

        public SettingException(String code, String message) {
            super(message);
            this.code = code;
            this.statusCode = 400;
        }

        public String getCode() {
            return code;
        }

        public int getStatusCode() {
            return statusCode;
        }
    }
}
