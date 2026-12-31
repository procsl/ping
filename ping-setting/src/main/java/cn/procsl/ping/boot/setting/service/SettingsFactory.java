package cn.procsl.ping.boot.setting.service;

import cn.procsl.ping.boot.setting.domain.SettingException;
import cn.procsl.ping.boot.setting.repository.SettingDefinitionRepository;
import cn.procsl.ping.boot.setting.repository.SettingScopeRepository;
import cn.procsl.ping.boot.setting.repository.SettingValueRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

@Service
public class SettingsFactory {

    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]*$");
    private static final int MAX_NAMESPACE_LENGTH = 64;
    private static final int MAX_INSTANCES = 256;

    private final SettingScopeRepository scopes;
    private final SettingDefinitionRepository definitions;
    private final SettingValueRepository values;
    private final TransactionTemplate transactions;
    private final SettingChangeNotifier notifier = new SettingChangeNotifier();
    private final Map<String, Settings> instances = new LinkedHashMap<>(16, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, Settings> eldest) {
            return size() > MAX_INSTANCES;
        }
    };

    public SettingsFactory(SettingScopeRepository scopes, SettingDefinitionRepository definitions,
                           SettingValueRepository values, PlatformTransactionManager transactionManager) {
        this.scopes = Objects.requireNonNull(scopes, "scopes 不能为空");
        this.definitions = Objects.requireNonNull(definitions, "definitions 不能为空");
        this.values = Objects.requireNonNull(values, "values 不能为空");
        this.transactions = new TransactionTemplate(
            Objects.requireNonNull(transactionManager, "transactionManager 不能为空"));
    }

    public Settings open(String namespace) {
        String key = requireNamespace(namespace);
        synchronized (this.instances) {
            return this.instances.computeIfAbsent(key, ignored -> new Settings(key, this.scopes, this.definitions,
                this.values, this.transactions, this.notifier));
        }
    }

    private static String requireNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            throw new SettingException("SETTING_INVALID_NAMESPACE", "命名空间不能为空");
        }
        if (namespace.length() > MAX_NAMESPACE_LENGTH || !NAMESPACE_PATTERN.matcher(namespace).matches()) {
            throw new SettingException("SETTING_INVALID_NAMESPACE",
                "命名空间只支持小写字母、数字、下划线、中划线，且以小写字母开头: " + namespace);
        }
        return namespace;
    }
}
