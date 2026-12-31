package cn.procsl.ping.boot.setting.service;

import cn.procsl.ping.boot.setting.domain.SettingDefinition;
import cn.procsl.ping.boot.setting.domain.SettingScope;
import cn.procsl.ping.boot.setting.domain.SettingValue;
import cn.procsl.ping.boot.setting.repository.SettingDefinitionRepository;
import cn.procsl.ping.boot.setting.repository.SettingScopeRepository;
import cn.procsl.ping.boot.setting.repository.SettingSpecifications;
import cn.procsl.ping.boot.setting.repository.SettingValueRepository;
import org.springframework.data.domain.Sort;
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

    private static final Sort SCOPE_SORT = Sort.by(
        Sort.Order.asc("sortOrder"), Sort.Order.asc("name"));
    private static final Sort KEY_SORT = Sort.by(Sort.Order.asc("settingKey"));

    private final String namespace;
    private final SettingScopeRepository scopes;
    private final SettingDefinitionRepository definitions;
    private final SettingValueRepository values;
    private final SettingValueCodec codec;
    private final TransactionTemplate transactions;

    SettingRegistrar(String namespace, SettingScopeRepository scopes,
                     SettingDefinitionRepository definitions, SettingValueRepository values,
                     SettingValueCodec codec, TransactionTemplate transactions) {
        this.namespace = namespace;
        this.scopes = scopes;
        this.definitions = definitions;
        this.values = values;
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
        SettingTransactions.execute(transactions, () -> {
            Map<String, SettingScope> existing = new LinkedHashMap<>();
            for (SettingScope scope : scopes.findAll(
                SettingSpecifications.scopes(namespace), SCOPE_SORT)) {
                existing.put(scope.getName(), scope);
            }
            for (Settings.ScopeSeed seed : normalized) {
                SettingScope scope = existing.get(seed.name());
                if (scope == null) {
                    scope = new SettingScope();
                    scope.setNamespace(namespace);
                    scope.setName(seed.name());
                    scope.setSortOrder(seed.sortOrder());
                    scope.setDescription(seed.description());
                    scopes.save(scope);
                } else if (scope.getSortOrder() != seed.sortOrder()
                    || !Objects.equals(scope.getDescription(), seed.description())) {
                    scope.setSortOrder(seed.sortOrder());
                    scope.setDescription(seed.description());
                    scopes.save(scope);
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
            SettingValueCodec.NormalizedValue defaultValue = seed.defaultValue() == null ? null
                : codec.normalize(type, seed.defaultValue());
            normalized.add(new NormalizedDefinition(key, type, description, defaultValue));
        }
        SettingTransactions.execute(transactions, () -> {
            Map<String, SettingDefinition> existing = new LinkedHashMap<>();
            for (SettingDefinition definition : definitions.findAll(
                SettingSpecifications.definitions(namespace), KEY_SORT)) {
                existing.put(definition.getSettingKey(), definition);
            }
            Instant now = Instant.now();
            for (NormalizedDefinition seed : normalized) {
                SettingDefinition definition = existing.get(seed.key());
                if (definition == null) {
                    definition = new SettingDefinition();
                    definition.setNamespace(namespace);
                    definition.setSettingKey(seed.key());
                    definition.setValueType(codec.encodeType(seed.valueType()));
                    definition.setDescription(seed.description());
                    definition.setDefaultValue(seed.defaultValue() == null ? null : seed.defaultValue().json());
                    definition.setCreatedAt(now);
                    definition.setUpdatedAt(now);
                    definitions.save(definition);
                    continue;
                }
                boolean typeChanged = !seed.valueType().name().equalsIgnoreCase(definition.getValueType());
                if (typeChanged) {
                    validateExistingValues(seed.key(), seed.valueType());
                }
                boolean changed = false;
                if (typeChanged) {
                    definition.setValueType(codec.encodeType(seed.valueType()));
                    changed = true;
                }
                if (!Objects.equals(definition.getDescription(), seed.description())) {
                    definition.setDescription(seed.description());
                    changed = true;
                }
                if (!codec.sameValue(seed.valueType(), definition.getDefaultValue(), seed.defaultValue())) {
                    definition.setDefaultValue(seed.defaultValue() == null ? null : seed.defaultValue().json());
                    changed = true;
                }
                if (changed) {
                    definition.setUpdatedAt(now);
                    definitions.save(definition);
                }
            }
        });
    }

    private void validateExistingValues(String key, Settings.ValueType newType) {
        for (SettingValue value : values.findAll(SettingSpecifications.valuesByKey(namespace, key))) {
            try {
                codec.decodeValue(newType, value.getValueJson());
            } catch (RuntimeException error) {
                throw Settings.invalid("SETTING_INVALID_VALUE",
                    "设置项 " + key + " 的已有值不兼容新类型 " + newType.name().toLowerCase(java.util.Locale.ROOT));
            }
        }
    }

    private record NormalizedDefinition(String key, Settings.ValueType valueType,
                                        String description,
                                        SettingValueCodec.NormalizedValue defaultValue) {
    }
}
