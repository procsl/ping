package cn.procsl.ping.boot.setting.service;

import cn.procsl.ping.boot.setting.domain.SettingDefinition;
import cn.procsl.ping.boot.setting.domain.SettingException;
import cn.procsl.ping.boot.setting.domain.SettingScope;
import cn.procsl.ping.boot.setting.domain.SettingValue;
import cn.procsl.ping.boot.setting.domain.ValueType;
import cn.procsl.ping.boot.setting.repository.SettingDefinitionRepository;
import cn.procsl.ping.boot.setting.repository.SettingScopeRepository;
import cn.procsl.ping.boot.setting.repository.SettingSpecifications;
import cn.procsl.ping.boot.setting.repository.SettingValueRepository;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.data.domain.Sort;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@RequiredArgsConstructor(access = AccessLevel.PACKAGE)
public final class Settings {

    private static final Sort SCOPE_SORT = Sort.by(
        Sort.Order.asc("sortOrder"), Sort.Order.asc("name"));
    private static final Sort KEY_SORT = Sort.by(Sort.Order.asc("settingKey"));
    private static final int MAX_SCOPE_ID_LENGTH = 255;
    private static final int MAX_ATTEMPTS = 3;
    private static final String DEFAULT_SOURCE = "$default";

    private final String namespace;
    private final SettingScopeRepository scopes;
    private final SettingDefinitionRepository definitions;
    private final SettingValueRepository values;
    private final TransactionTemplate transactions;
    private final SettingChangeNotifier notifier;

    public List<DefinitionView> schema() {
        return definitions().stream()
            .map(d -> new DefinitionView(d.getSettingKey(), d.getValueType(), d.getDescription(),
                d.decodeDefault()))
            .toList();
    }

    public List<ScopeView> scopes() {
        return this.scopes.findAll(SettingSpecifications.scopes(this.namespace), SCOPE_SORT)
            .stream()
            .map(s -> new ScopeView(s.getName(), s.getSortOrder(), s.getDescription()))
            .toList();
    }

    public ResolvedView resolve(List<ScopeRef> requestedScopes) {
        Map<String, SettingScope> registered = new LinkedHashMap<>();
        for (SettingScope scope : this.scopes.findAll(SettingSpecifications.scopes(this.namespace), SCOPE_SORT)) {
            registered.put(scope.getName(), scope);
        }
        List<ScopeRef> requested = requireScopeRefs(requestedScopes, registered.keySet());
        Map<String, SettingDefinition> byKey = definitionsByKey();
        Map<String, Object> effective = new LinkedHashMap<>();
        Map<String, String> sources = new LinkedHashMap<>();
        for (SettingDefinition definition : byKey.values()) {
            if (definition.getDefaultValue() != null) {
                effective.put(definition.getSettingKey(), definition.decodeDefault());
                sources.put(definition.getSettingKey(), DEFAULT_SOURCE);
            }
        }
        if (requested.isEmpty()) {
            return new ResolvedView(effective, sources);
        }
        requested.sort(Comparator.comparingInt((ScopeRef ref) ->
                registered.get(ref.name()).getSortOrder()).thenComparing(ScopeRef::name));
        Map<String, String> scopeIds = new LinkedHashMap<>();
        for (ScopeRef ref : requested) {
            scopeIds.put(ref.name(), ref.id());
        }
        Map<String, List<SettingValue>> grouped = new LinkedHashMap<>();
        for (SettingValue value : this.values.findAll(
            SettingSpecifications.valuesInScopes(this.namespace, scopeIds), KEY_SORT)) {
            grouped.computeIfAbsent(value.getScopeName(), key -> new ArrayList<>()).add(value);
        }
        for (ScopeRef ref : requested) {
            for (SettingValue value : grouped.getOrDefault(ref.name(), List.of())) {
                SettingDefinition definition = byKey.get(value.getSettingKey());
                if (definition != null) {
                    effective.put(value.getSettingKey(), value.decode(definition));
                    sources.put(value.getSettingKey(), ref.name());
                }
            }
        }
        return new ResolvedView(effective, sources);
    }

    public ValuesView values(ScopeRef scope) {
        ScopeRef normalized = requireScope(scope);
        requireRegisteredScope(normalized.name());
        Map<String, SettingDefinition> byKey = definitionsByKey();
        Map<String, Object> result = new LinkedHashMap<>();
        for (SettingValue value : this.values.findAll(
            SettingSpecifications.values(this.namespace, normalized.name(), normalized.id()), KEY_SORT)) {
            SettingDefinition definition = byKey.get(value.getSettingKey());
            if (definition != null) {
                result.put(value.getSettingKey(), value.decode(definition));
            }
        }
        return new ValuesView(normalized, result);
    }

    public ValuesView write(Write write) {
        if (write == null) {
            throw new SettingException("SETTING_INVALID_ARGUMENT", "设置写入内容不能为空");
        }
        ScopeRef scope = requireScope(write.scope());
        requireRegisteredScope(scope.name());
        Map<String, SettingDefinition> byKey = definitionsByKey();
        Map<String, Object> requestedValues = write.values() == null ? Map.of() : write.values();
        List<String> requestedClear = write.clear() == null ? List.of() : write.clear();
        Map<String, Object> setRaw = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : requestedValues.entrySet()) {
            String key = SettingDefinition.requireKey(entry.getKey());
            requireDefinition(byKey, key);
            setRaw.put(key, entry.getValue());
        }
        Set<String> clearKeys = new LinkedHashSet<>();
        for (String rawKey : requestedClear) {
            String key = SettingDefinition.requireKey(rawKey);
            requireDefinition(byKey, key);
            if (setRaw.containsKey(key)) {
                throw new SettingException("SETTING_INVALID_ARGUMENT",
                    "设置项不能同时出现在 values 和 clear 中: " + key);
            }
            clearKeys.add(key);
        }
        Map<String, SettingValue> finalRows = new LinkedHashMap<>();
        runTx(() -> {
            Map<String, SettingValue> existing = new LinkedHashMap<>();
            for (SettingValue value : this.values.findAll(
                SettingSpecifications.values(this.namespace, scope.name(), scope.id()), KEY_SORT)) {
                existing.put(value.getSettingKey(), value);
            }
            Set<String> setKeys = new LinkedHashSet<>();
            Set<String> clearedKeys = new LinkedHashSet<>();
            for (Map.Entry<String, Object> entry : setRaw.entrySet()) {
                String key = entry.getKey();
                SettingDefinition definition = byKey.get(key);
                SettingValue value = existing.get(key);
                if (value == null) {
                    SettingValue created = SettingValue.of(this.namespace, scope.name(), scope.id(),
                        definition, entry.getValue());
                    this.values.save(created);
                    existing.put(key, created);
                    setKeys.add(key);
                } else if (value.apply(entry.getValue(), definition)) {
                    this.values.save(value);
                    setKeys.add(key);
                }
            }
            for (String key : clearKeys) {
                SettingValue value = existing.remove(key);
                if (value != null) {
                    this.values.delete(value);
                    clearedKeys.add(key);
                }
            }
            if (!setKeys.isEmpty() || !clearedKeys.isEmpty()) {
                this.notifier.notifyAfterCommit(this.namespace,
                    new Change(scope, Set.copyOf(setKeys), Set.copyOf(clearedKeys)));
            }
            finalRows.putAll(existing);
        });
        Map<String, Object> valuesAfter = new LinkedHashMap<>();
        for (Map.Entry<String, SettingValue> entry : finalRows.entrySet()) {
            SettingDefinition definition = byKey.get(entry.getKey());
            if (definition != null) {
                valuesAfter.put(entry.getKey(), entry.getValue().decode(definition));
            }
        }
        return new ValuesView(scope, valuesAfter);
    }

    public void registerScopes(List<ScopeSeed> seeds) {
        if (seeds == null || seeds.isEmpty()) {
            return;
        }
        Map<String, ScopeSeed> unique = new LinkedHashMap<>();
        for (ScopeSeed seed : seeds) {
            if (seed == null) {
                throw new SettingException("SETTING_INVALID_ARGUMENT", "作用域定义不能为空");
            }
            String name = SettingScope.requireName(seed.name());
            if (unique.putIfAbsent(name, seed) != null) {
                throw new SettingException("SETTING_INVALID_ARGUMENT", "作用域重复: " + name);
            }
        }
        runTx(() -> {
            Map<String, SettingScope> existing = new LinkedHashMap<>();
            for (SettingScope scope : this.scopes.findAll(
                SettingSpecifications.scopes(this.namespace), SCOPE_SORT)) {
                existing.put(scope.getName(), scope);
            }
            for (Map.Entry<String, ScopeSeed> entry : unique.entrySet()) {
                ScopeSeed seed = entry.getValue();
                SettingScope scope = existing.get(entry.getKey());
                if (scope == null) {
                    this.scopes.save(SettingScope.of(this.namespace, seed.name(),
                        seed.sortOrder(), seed.description()));
                } else if (scope.apply(seed.sortOrder(), seed.description())) {
                    this.scopes.save(scope);
                }
            }
        });
    }

    public void registerDefinitions(List<DefinitionSeed> seeds) {
        if (seeds == null || seeds.isEmpty()) {
            return;
        }
        Map<String, DefinitionSeed> unique = new LinkedHashMap<>();
        for (DefinitionSeed seed : seeds) {
            if (seed == null) {
                throw new SettingException("SETTING_INVALID_ARGUMENT", "设置项定义不能为空");
            }
            String key = SettingDefinition.requireKey(seed.key());
            if (unique.putIfAbsent(key, seed) != null) {
                throw new SettingException("SETTING_INVALID_ARGUMENT", "设置项定义重复: " + key);
            }
        }
        runTx(() -> {
            Map<String, SettingDefinition> existing = new LinkedHashMap<>();
            for (SettingDefinition definition : definitions()) {
                existing.put(definition.getSettingKey(), definition);
            }
            for (Map.Entry<String, DefinitionSeed> entry : unique.entrySet()) {
                DefinitionSeed seed = entry.getValue();
                SettingDefinition definition = existing.get(entry.getKey());
                if (definition == null) {
                    this.definitions.save(SettingDefinition.of(this.namespace, entry.getKey(),
                        seed.valueType(), seed.description(), seed.defaultValue()));
                } else {
                    List<SettingValue> currentValues = definition.getValueType().equals(
                        ValueType.parse(seed.valueType()).code())
                        ? List.of()
                        : this.values.findAll(SettingSpecifications.valuesByKey(
                            this.namespace, definition.getSettingKey()));
                    if (definition.apply(seed.valueType(), seed.description(), seed.defaultValue(), currentValues)) {
                        this.definitions.save(definition);
                    }
                }
            }
        });
    }

    public Runnable subscribe(ChangeListener listener) {
        return this.notifier.subscribe(this.namespace, listener);
    }

    private void runTx(Runnable action) {
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            action.run();
            return;
        }
        for (int attempt = 1; ; attempt++) {
            try {
                this.transactions.executeWithoutResult(status -> action.run());
                return;
            } catch (DataIntegrityViolationException | OptimisticLockingFailureException error) {
                if (attempt >= MAX_ATTEMPTS) {
                    throw error;
                }
            }
        }
    }

    private List<SettingDefinition> definitions() {
        return this.definitions.findAll(SettingSpecifications.definitions(this.namespace), KEY_SORT);
    }

    private Map<String, SettingDefinition> definitionsByKey() {
        Map<String, SettingDefinition> result = new LinkedHashMap<>();
        for (SettingDefinition definition : definitions()) {
            result.put(definition.getSettingKey(), definition);
        }
        return result;
    }

    private void requireRegisteredScope(String name) {
        if (this.scopes.findOne(SettingSpecifications.scope(this.namespace, name)).isEmpty()) {
            throw new SettingException("SETTING_SCOPE_UNKNOWN", "作用域未注册: " + name, 404);
        }
    }

    private static ScopeRef requireScope(ScopeRef scope) {
        if (scope == null) {
            throw new SettingException("SETTING_INVALID_SCOPE", "作用域不能为空");
        }
        String name = SettingScope.requireName(scope.name());
        String id = scope.id() == null ? "" : scope.id();
        if (id.length() > MAX_SCOPE_ID_LENGTH) {
            throw new SettingException("SETTING_INVALID_SCOPE",
                "作用域 ID 长度不能超过 " + MAX_SCOPE_ID_LENGTH);
        }
        return new ScopeRef(name, id);
    }

    private static List<ScopeRef> requireScopeRefs(List<ScopeRef> scopes, Collection<String> registered) {
        if (scopes == null || scopes.isEmpty()) {
            return new ArrayList<>();
        }
        List<ScopeRef> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ScopeRef scope : scopes) {
            ScopeRef normalized = requireScope(scope);
            if (!registered.contains(normalized.name())) {
                throw new SettingException("SETTING_SCOPE_UNKNOWN", "作用域未注册: " + normalized.name(), 404);
            }
            if (!seen.add(normalized.name())) {
                throw new SettingException("SETTING_SCOPE_DUPLICATE", "作用域重复: " + normalized.name());
            }
            result.add(normalized);
        }
        return result;
    }

    private static SettingDefinition requireDefinition(Map<String, SettingDefinition> byKey, String key) {
        SettingDefinition definition = byKey.get(key);
        if (definition == null) {
            throw new SettingException("SETTING_UNKNOWN", "设置项未注册: " + key, 404);
        }
        return definition;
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
}
