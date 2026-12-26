package cn.procsl.ping.boot.setting;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SettingResolver {

    private final String system;
    private final SettingStore store;
    private final SettingValueCodec codec;

    SettingResolver(String system, SettingStore store, SettingValueCodec codec) {
        this.system = system;
        this.store = store;
        this.codec = codec;
    }

    List<Settings.DefinitionView> schema() {
        return definitions().stream()
            .map(definition -> new Settings.DefinitionView(
                definition.getSettingKey(),
                definition.getValueType(),
                definition.getDescription(),
                codec.decodeDefault(definition)))
            .toList();
    }

    List<Settings.ScopeView> scopes() {
        return store.findScopes(system).stream()
            .map(scope -> new Settings.ScopeView(scope.getName(), scope.getSortOrder(),
                scope.getDescription()))
            .toList();
    }

    Settings.ResolvedView resolve(List<Settings.ScopeRef> scopes) {
        List<Settings.ScopeRef> requested = SettingValidator.normalizeScopeRefs(scopes, this);
        Map<String, SettingDefinition> definitions = definitionsByKey();
        Map<String, Object> effective = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        for (SettingDefinition definition : definitions.values()) {
            if (definition.getDefaultValue() != null) {
                effective.put(definition.getSettingKey(), codec.decodeDefault(definition));
                sources.put(definition.getSettingKey(), "default");
            }
        }
        if (requested.isEmpty()) {
            return new Settings.ResolvedView(effective, sources);
        }
        Map<String, Integer> order = scopeOrder();
        requested.sort(Comparator.comparingInt(ref -> order.getOrDefault(ref.name(), Integer.MAX_VALUE)));
        for (Settings.ScopeRef ref : requested) {
            for (SettingValue value : store.findValues(system, ref.name(), ref.id())) {
                SettingDefinition definition = definitions.get(value.getSettingKey());
                if (definition == null) {
                    continue;
                }
                effective.put(value.getSettingKey(), codec.decode(definition, value.getValueJson()));
                sources.put(value.getSettingKey(), ref.name());
            }
        }
        return new Settings.ResolvedView(effective, sources);
    }

    Settings.ValuesView values(Settings.ScopeRef scope) {
        Settings.ScopeRef normalized = SettingValidator.requireScope(scope);
        requireRegisteredScope(normalized.name());
        Map<String, SettingDefinition> definitions = definitionsByKey();
        Map<String, Object> result = new LinkedHashMap<>();
        for (SettingValue value : store.findValues(system, normalized.name(), normalized.id())) {
            SettingDefinition definition = definitions.get(value.getSettingKey());
            if (definition != null) {
                result.put(value.getSettingKey(), codec.decode(definition, value.getValueJson()));
            }
        }
        return new Settings.ValuesView(normalized, result);
    }

    void requireRegisteredScope(String name) {
        if (store.findScope(system, name).isEmpty()) {
            throw Settings.invalid("SETTING_SCOPE_UNKNOWN", "作用域未注册: " + name);
        }
    }

    List<SettingDefinition> definitions() {
        return store.findDefinitions(system);
    }

    Map<String, SettingDefinition> definitionsByKey() {
        Map<String, SettingDefinition> result = new LinkedHashMap<>();
        for (SettingDefinition definition : definitions()) {
            result.put(definition.getSettingKey(), definition);
        }
        return result;
    }

    SettingDefinition requireDefinition(Map<String, SettingDefinition> definitions, String key) {
        SettingDefinition definition = definitions.get(key);
        if (definition == null) {
            throw Settings.invalid("SETTING_UNKNOWN", "设置项未注册: " + key);
        }
        return definition;
    }

    private Map<String, Integer> scopeOrder() {
        Map<String, Integer> result = new LinkedHashMap<>();
        for (SettingScope scope : store.findScopes(system)) {
            result.put(scope.getName(), scope.getSortOrder());
        }
        return result;
    }
}
