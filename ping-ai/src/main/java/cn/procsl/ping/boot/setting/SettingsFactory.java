package cn.procsl.ping.boot.setting;

import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.util.Objects;

@Service
public class SettingsFactory {

    private final SettingStore store;
    private final JsonMapper json;
    private final TransactionTemplate transactions;
    private final SettingChangeNotifier notifier;

    public SettingsFactory(SettingStore store, JsonMapper json,
                           PlatformTransactionManager transactionManager,
                           SettingChangeNotifier notifier) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.json = Objects.requireNonNull(json, "json 不能为空");
        this.transactions = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager 不能为空"));
        this.notifier = Objects.requireNonNull(notifier, "notifier 不能为空");
    }

    public Settings open(String system) {
        String normalized = SettingValidator.requireSystem(system);
        SettingValueCodec codec = new SettingValueCodec(json);
        SettingResolver resolver = new SettingResolver(normalized, store, codec);
        SettingRegistrar registrar = new SettingRegistrar(normalized, store, codec, transactions);
        SettingWriter writer = new SettingWriter(
            normalized, store, codec, resolver, transactions, notifier);
        return new Settings(normalized, registrar, resolver, writer, notifier);
    }
}
