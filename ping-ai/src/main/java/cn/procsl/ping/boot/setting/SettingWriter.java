package cn.procsl.ping.boot.setting;

import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class SettingWriter {

    private final String system;
    private final SettingStore store;
    private final SettingValueCodec codec;
    private final SettingResolver resolver;
    private final TransactionTemplate transactions;
    private final SettingChangeNotifier notifier;

    SettingWriter(String system, SettingStore store, SettingValueCodec codec,
                  SettingResolver resolver, TransactionTemplate transactions,
                  SettingChangeNotifier notifier) {
        this.system = system;
        this.store = store;
        this.codec = codec;
        this.resolver = resolver;
        this.transactions = transactions;
        this.notifier = notifier;
    }

    Settings.ScopeRef write(Settings.Write write) {
        if (write == null) {
            throw Settings.invalid("SETTING_INVALID_ARGUMENT", "设置写入内容不能为空");
        }
        Settings.ScopeRef scope = SettingValidator.requireScope(write.scope());
        resolver.requireRegisteredScope(scope.name());
        Map<String, Object> requestedValues = write.values() == null ? Map.of() : write.values();
        List<String> requestedClear = write.clear() == null ? List.of() : write.clear();
        Map<String, SettingDefinition> definitions = resolver.definitionsByKey();
        Map<String, SettingValueCodec.NormalizedValue> normalizedValues = new LinkedHashMap<>();
        Set<String> clearKeys = new LinkedHashSet<>();
        for (Map.Entry<String, Object> entry : requestedValues.entrySet()) {
            String key = SettingValidator.requireKey(entry.getKey());
            SettingDefinition definition = resolver.requireDefinition(definitions, key);
            normalizedValues.put(key, codec.normalize(definition, entry.getValue()));
        }
        for (String rawKey : requestedClear) {
            String key = SettingValidator.requireKey(rawKey);
            resolver.requireDefinition(definitions, key);
            if (normalizedValues.containsKey(key)) {
                throw Settings.invalid("SETTING_INVALID_ARGUMENT", "设置项不能同时出现在 values 和 clear 中: " + key);
            }
            clearKeys.add(key);
        }
        Set<String> setKeys = new LinkedHashSet<>();
        Set<String> clearedKeys = new LinkedHashSet<>();
        transactions.executeWithoutResult(status -> {
            Map<String, SettingValue> existing = new LinkedHashMap<>();
            for (SettingValue value : store.findValues(system, scope.name(), scope.id())) {
                existing.put(value.getSettingKey(), value);
            }
            Instant now = Instant.now();
            for (Map.Entry<String, SettingValueCodec.NormalizedValue> entry : normalizedValues.entrySet()) {
                String key = entry.getKey();
                SettingValueCodec.NormalizedValue normalized = entry.getValue();
                SettingValue value = existing.get(key);
                if (value == null) {
                    value = new SettingValue();
                    value.setSystem(system);
                    value.setScopeName(scope.name());
                    value.setScopeId(scope.id());
                    value.setSettingKey(key);
                    value.setValueJson(normalized.json());
                    value.setUpdatedAt(now);
                    store.saveValue(value);
                    existing.put(key, value);
                    setKeys.add(key);
                } else if (!normalized.json().equals(value.getValueJson())) {
                    value.setValueJson(normalized.json());
                    value.setUpdatedAt(now);
                    store.saveValue(value);
                    setKeys.add(key);
                }
            }
            for (String key : clearKeys) {
                SettingValue value = existing.remove(key);
                if (value != null) {
                    store.deleteValue(value);
                    clearedKeys.add(key);
                }
            }
            if (!setKeys.isEmpty() || !clearedKeys.isEmpty()) {
                notifier.notifyAfterCommit(system,
                    new Settings.Change(scope, Set.copyOf(setKeys), Set.copyOf(clearedKeys)));
            }
        });
        return scope;
    }
}
