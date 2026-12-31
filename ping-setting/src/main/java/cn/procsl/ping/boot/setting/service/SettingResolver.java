package cn.procsl.ping.boot.setting.service;

import cn.procsl.ping.boot.setting.domain.SettingDefinition;
import cn.procsl.ping.boot.setting.domain.SettingScope;
import cn.procsl.ping.boot.setting.domain.SettingValue;
import cn.procsl.ping.boot.setting.repository.SettingDefinitionRepository;
import cn.procsl.ping.boot.setting.repository.SettingScopeRepository;
import cn.procsl.ping.boot.setting.repository.SettingSpecifications;
import cn.procsl.ping.boot.setting.repository.SettingValueRepository;
import org.springframework.data.domain.Sort;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

final class SettingResolver {

    private static final Sort SCOPE_SORT = Sort.by(
        Sort.Order.asc("sortOrder"), Sort.Order.asc("name"));
    private static final Sort KEY_SORT = Sort.by(Sort.Order.asc("settingKey"));

    private final String namespace;
    private final SettingScopeRepository scopes;
    private final SettingDefinitionRepository definitions;
    private final SettingValueRepository values;
    private final SettingValueCodec codec;

    SettingResolver(String namespace, SettingScopeRepository scopes,
                    SettingDefinitionRepository definitions, SettingValueRepository values,
                    SettingValueCodec codec) {
        this.namespace = namespace;
        this.scopes = scopes;
        this.definitions = definitions;
        this.values = values;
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
        return scopes.findAll(SettingSpecifications.scopes(namespace), SCOPE_SORT).stream()
            .map(scope -> new Settings.ScopeView(scope.getName(), scope.getSortOrder(),
                scope.getDescription()))
            .toList();
    }

    Settings.ResolvedView resolve(List<Settings.ScopeRef> requestedScopes) {
        Map<String, SettingScope> registered = registeredScopes();
        List<Settings.ScopeRef> requested =
            SettingValidator.normalizeScopeRefs(requestedScopes, registered.keySet());
        Map<String, SettingDefinition> definitionMap = definitionsByKey();
        Map<String, Object> effective = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        for (SettingDefinition definition : definitionMap.values()) {
            if (definition.getDefaultValue() != null) {
                effective.put(definition.getSettingKey(), codec.decodeDefault(definition));
                sources.put(definition.getSettingKey(), "default");
            }
        }
        if (requested.isEmpty()) {
            return new Settings.ResolvedView(effective, sources);
        }
        requested.sort(Comparator.comparingInt((Settings.ScopeRef ref) ->
                registered.get(ref.name()).getSortOrder())
            .thenComparing(Settings.ScopeRef::name));
        Map<String, String> scopeIds = new LinkedHashMap<>();
        for (Settings.ScopeRef ref : requested) {
            scopeIds.put(ref.name(), ref.id());
        }
        Map<String, List<SettingValue>> valuesByScope = new LinkedHashMap<>();
        for (SettingValue value : values.findAll(
            SettingSpecifications.valuesInScopes(namespace, scopeIds), KEY_SORT)) {
            valuesByScope.computeIfAbsent(value.getScopeName(), key -> new ArrayList<>()).add(value);
        }
        for (Settings.ScopeRef ref : requested) {
            for (SettingValue value : valuesByScope.getOrDefault(ref.name(), List.of())) {
                SettingDefinition definition = definitionMap.get(value.getSettingKey());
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
        Map<String, SettingDefinition> definitionMap = definitionsByKey();
        Map<String, Object> result = new LinkedHashMap<>();
        for (SettingValue value : values.findAll(
            SettingSpecifications.values(namespace, normalized.name(), normalized.id()), KEY_SORT)) {
            SettingDefinition definition = definitionMap.get(value.getSettingKey());
            if (definition != null) {
                result.put(value.getSettingKey(), codec.decode(definition, value.getValueJson()));
            }
        }
        return new Settings.ValuesView(normalized, result);
    }

    void requireRegisteredScope(String name) {
        if (scopes.findOne(SettingSpecifications.scope(namespace, name)).isEmpty()) {
            throw Settings.invalid("SETTING_SCOPE_UNKNOWN", "作用域未注册: " + name);
        }
    }

    List<SettingDefinition> definitions() {
        return definitions.findAll(SettingSpecifications.definitions(namespace), KEY_SORT);
    }

    Map<String, SettingDefinition> definitionsByKey() {
        Map<String, SettingDefinition> result = new LinkedHashMap<>();
        for (SettingDefinition definition : definitions()) {
            result.put(definition.getSettingKey(), definition);
        }
        return result;
    }

    SettingDefinition requireDefinition(Map<String, SettingDefinition> definitionMap, String key) {
        SettingDefinition definition = definitionMap.get(key);
        if (definition == null) {
            throw Settings.invalid("SETTING_UNKNOWN", "设置项未注册: " + key);
        }
        return definition;
    }

    private Map<String, SettingScope> registeredScopes() {
        Map<String, SettingScope> result = new LinkedHashMap<>();
        for (SettingScope scope : scopes.findAll(SettingSpecifications.scopes(namespace), SCOPE_SORT)) {
            result.put(scope.getName(), scope);
        }
        return result;
    }
}
