package cn.procsl.ping.boot.setting.service;

import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class SettingService {

    private final SettingsFactory settings;

    public SettingService(SettingsFactory settings) {
        this.settings = settings;
    }

    public List<Settings.DefinitionView> definitions(String namespace) {
        return settings.open(namespace).schema();
    }

    public List<Settings.ScopeView> scopes(String namespace) {
        return settings.open(namespace).scopes();
    }

    public Settings.ResolvedView resolvedValues(String namespace, List<String> scopes,
                                                List<String> scopeIds) {
        List<String> names = scopes == null ? List.of() : scopes;
        List<String> ids = scopeIds == null ? List.of() : scopeIds;
        if (ids.size() > names.size()) {
            throw Settings.invalid("SETTING_INVALID_ARGUMENT", "scope_id 数量不能超过 scope");
        }
        List<Settings.ScopeRef> refs = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            refs.add(new Settings.ScopeRef(names.get(i), i < ids.size() ? ids.get(i) : ""));
        }
        return settings.open(namespace).resolve(refs);
    }

    public Settings.ResolvedView resolve(String namespace, List<Settings.ScopeRef> scopes) {
        return settings.open(namespace).resolve(scopes);
    }

    public Settings.ValuesView values(String namespace, String scope, String scopeId) {
        return settings.open(namespace).values(new Settings.ScopeRef(scope, scopeId));
    }

    public Settings.ValuesView patchValues(String namespace, String scope, String scopeId,
                                           Map<String, Object> values, List<String> clear) {
        Settings settingsInstance = settings.open(namespace);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        settingsInstance.write(new Settings.Write(ref,
            values == null ? Map.of() : values,
            clear == null ? List.of() : clear));
        return settingsInstance.values(ref);
    }

    public Settings.ValuesView putValue(String namespace, String scope, String scopeId,
                                        String key, Object value) {
        Settings settingsInstance = settings.open(namespace);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(key, value);
        settingsInstance.write(new Settings.Write(ref, values, List.of()));
        return settingsInstance.values(ref);
    }

    public void deleteValue(String namespace, String scope, String scopeId, String key) {
        settings.open(namespace).write(new Settings.Write(
            new Settings.ScopeRef(scope, scopeId), Map.of(), List.of(key)));
    }
}
