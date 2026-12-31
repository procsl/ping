package cn.procsl.ping.boot.setting.service;

import cn.procsl.ping.boot.setting.repository.SettingDefinitionRepository;
import cn.procsl.ping.boot.setting.repository.SettingScopeRepository;
import cn.procsl.ping.boot.setting.repository.SettingValueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;

@Service
public class SettingsFactory {

    private final SettingScopeRepository scopes;
    private final SettingDefinitionRepository definitions;
    private final SettingValueRepository values;
    private final JsonMapper json;
    private final TransactionTemplate transactions;
    private final SettingChangeNotifier notifier;

    public SettingsFactory(SettingScopeRepository scopes, SettingDefinitionRepository definitions,
                           SettingValueRepository values, JsonMapper json,
                           PlatformTransactionManager transactionManager,
                           SettingChangeNotifier notifier) {
        this.scopes = Objects.requireNonNull(scopes, "scopes 不能为空");
        this.definitions = Objects.requireNonNull(definitions, "definitions 不能为空");
        this.values = Objects.requireNonNull(values, "values 不能为空");
        this.json = Objects.requireNonNull(json, "json 不能为空");
        this.transactions = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager 不能为空"));
        this.notifier = Objects.requireNonNull(notifier, "notifier 不能为空");
    }

    public Settings open(String namespace) {
        String normalized = SettingValidator.requireNamespace(namespace);
        SettingValueCodec codec = new SettingValueCodec(json);
        SettingResolver resolver = new SettingResolver(
            normalized, scopes, definitions, values, codec);
        SettingRegistrar registrar = new SettingRegistrar(
            normalized, scopes, definitions, values, codec, transactions);
        SettingWriter writer = new SettingWriter(
            normalized, values, codec, resolver, transactions, notifier);
        return new Settings(normalized, registrar, resolver, writer, notifier);
    }
}
