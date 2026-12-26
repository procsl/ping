package cn.procsl.ping.boot.setting;

import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

final class SettingRegistrar {

    private final String system;
    private final SettingStore store;
    private final SettingValueCodec codec;
    private final TransactionTemplate transactions;

    SettingRegistrar(String system, SettingStore store, SettingValueCodec codec,
                     TransactionTemplate transactions) {
        this.system = system;
        this.store = store;
        this.codec = codec;
        this.transactions = transactions;
    }

    void registerScopes(List<Settings.ScopeSeed> seeds) {
        if (seeds == null || seeds.isEmpty()) {
            return;
        }
        List<Settings.ScopeSeed> normalized = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Settings.ScopeSeed seed : seeds) {
            if (seed == null) {
                throw Settings.invalid("SETTING_INVALID_ARGUMENT", "作用域定义不能为空");
            }
            String name = SettingValidator.requireScopeName(seed.name());
            if (!names.add(name)) {
                throw Settings.invalid("SETTING_INVALID_ARGUMENT", "作用域重复: " + name);
            }
            String description = SettingValidator.normalizeDescription(
                seed.description(), SettingValidator.maxScopeDescriptionLength());
            normalized.add(new Settings.ScopeSeed(name, seed.sortOrder(), description));
        }
        transactions.executeWithoutResult(status -> {
            Map<String, SettingScope> existing = new LinkedHashMap<>();
            for (SettingScope scope : store.findScopes(system)) {
                existing.put(scope.getName(), scope);
            }
            for (Settings.ScopeSeed seed : normalized) {
                SettingScope scope = existing.get(seed.name());
                if (scope == null) {
                    scope = new SettingScope();
                    scope.setSystem(system);
                    scope.setName(seed.name());
                    scope.setSortOrder(seed.sortOrder());
                    scope.setDescription(seed.description());
                    store.saveScope(scope);
                } else if (scope.getSortOrder() != seed.sortOrder()
                    || !Objects.equals(scope.getDescription(), seed.description())) {
                    scope.setSortOrder(seed.sortOrder());
                    scope.setDescription(seed.description());
                    store.saveScope(scope);
                }
            }
        });
    }

    void registerDefinitions(List<Settings.DefinitionSeed> seeds) {
        if (seeds == null || seeds.isEmpty()) {
            return;
        }
        List<NormalizedDefinition> normalized = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Settings.DefinitionSeed seed : seeds) {
            if (seed == null) {
                throw Settings.invalid("SETTING_INVALID_ARGUMENT", "设置项定义不能为空");
            }
            String key = SettingValidator.requireKey(seed.key());
            if (!keys.add(key)) {
                throw Settings.invalid("SETTING_INVALID_ARGUMENT", "设置项定义重复: " + key);
            }
            Settings.ValueType type = Settings.ValueType.parse(seed.valueType());
            String description = SettingValidator.normalizeDescription(
                seed.description(), SettingValidator.maxDescriptionLength());
            String defaultJson = seed.defaultValue() == null ? null
                : codec.normalize(type, seed.defaultValue()).json();
            normalized.add(new NormalizedDefinition(key, type, description, defaultJson));
        }
        transactions.executeWithoutResult(status -> {
            Map<String, SettingDefinition> existing = new LinkedHashMap<>();
            for (SettingDefinition definition : store.findDefinitions(system)) {
                existing.put(definition.getSettingKey(), definition);
            }
            Instant now = Instant.now();
            for (NormalizedDefinition seed : normalized) {
                SettingDefinition definition = existing.get(seed.key());
                if (definition == null) {
                    definition = new SettingDefinition();
                    definition.setSystem(system);
                    definition.setSettingKey(seed.key());
                    definition.setValueType(codec.encodeType(seed.valueType()));
                    definition.setDescription(seed.description());
                    definition.setDefaultValue(seed.defaultValue());
                    definition.setCreatedAt(now);
                    definition.setUpdatedAt(now);
                    store.saveDefinition(definition);
                    continue;
                }
                if (!seed.valueType().name().equalsIgnoreCase(definition.getValueType())) {
                    validateExistingValues(seed.key(), seed.valueType());
                }
                boolean changed = false;
                if (!seed.valueType().name().equalsIgnoreCase(definition.getValueType())) {
                    definition.setValueType(codec.encodeType(seed.valueType()));
                    changed = true;
                }
                if (!Objects.equals(definition.getDescription(), seed.description())) {
                    definition.setDescription(seed.description());
                    changed = true;
                }
                if (!Objects.equals(definition.getDefaultValue(), seed.defaultValue())) {
                    definition.setDefaultValue(seed.defaultValue());
                    changed = true;
                }
                if (changed) {
                    definition.setUpdatedAt(now);
                    store.saveDefinition(definition);
                }
            }
        });
    }

    private void validateExistingValues(String key, Settings.ValueType newType) {
        for (SettingValue value : store.findValuesByKey(system, key)) {
            try {
                codec.decodeValue(newType, value.getValueJson());
            } catch (RuntimeException error) {
                throw Settings.invalid("SETTING_INVALID_VALUE",
                    "设置项 " + key + " 的已有值不兼容新类型 " + newType.name().toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    private record NormalizedDefinition(String key, Settings.ValueType valueType,
                                        String description, String defaultValue) {
    }
}
