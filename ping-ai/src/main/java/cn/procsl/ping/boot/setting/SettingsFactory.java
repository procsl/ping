package cn.procsl.ping.boot.setting;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SettingsFactory {

    private final JpaRepository<SettingScope, Long> scopes;
    private final JpaRepository<SettingDefinition, Long> definitions;
    private final JpaRepository<SettingValue, Long> values;
    private final JsonMapper json;
    private final TransactionTemplate transactions;
    private final ConcurrentHashMap<String, Settings> instances = new ConcurrentHashMap<>();

    public SettingsFactory(JpaRepository<SettingScope, Long> scopes,
                           JpaRepository<SettingDefinition, Long> definitions,
                           JpaRepository<SettingValue, Long> values,
                           JsonMapper json,
                           PlatformTransactionManager transactionManager) {
        this.scopes = Objects.requireNonNull(scopes, "scopes 不能为空");
        this.definitions = Objects.requireNonNull(definitions, "definitions 不能为空");
        this.values = Objects.requireNonNull(values, "values 不能为空");
        this.json = Objects.requireNonNull(json, "json 不能为空");
        this.transactions = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager 不能为空"));
    }

    public Settings open(String system) {
        String normalized = Settings.requireSystem(system);
        return instances.computeIfAbsent(normalized, key ->
            new Settings(key, scopes, definitions, values, json, transactions));
    }
}
