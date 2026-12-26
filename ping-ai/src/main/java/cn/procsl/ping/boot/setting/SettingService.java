package cn.procsl.ping.boot.setting;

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

    public List<Settings.DefinitionView> definitions(String system) {
        return settings.open(system).schema();
    }

    public List<Settings.ScopeView> scopes(String system) {
        return settings.open(system).scopes();
    }

    public Settings.ResolvedView resolvedValues(String system, List<String> scopes,
                                                List<String> scopeIds) {
        List<String> names = scopes == null ? List.of() : scopes;
        List<String> ids = scopeIds == null ? List.of() : scopeIds;
        if (ids.size() > names.size()) {
            throw new IllegalArgumentException("scope_id 数量不能超过 scope");
        }
        List<Settings.ScopeRef> refs = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            refs.add(new Settings.ScopeRef(names.get(i), i < ids.size() ? ids.get(i) : ""));
        }
        return settings.open(system).resolve(refs);
    }

    public Settings.ResolvedView resolve(String system, List<Settings.ScopeRef> scopes) {
        return settings.open(system).resolve(scopes);
    }

    public Settings.ValuesView values(String system, String scope, String scopeId) {
        return settings.open(system).values(new Settings.ScopeRef(scope, scopeId));
    }

    public Settings.ValuesView patchValues(String system, String scope, String scopeId,
                                           Map<String, Object> values, List<String> clear) {
        Settings settingsInstance = settings.open(system);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        settingsInstance.write(new Settings.Write(ref,
            values == null ? Map.of() : values,
            clear == null ? List.of() : clear));
        return settingsInstance.values(ref);
    }

    public Settings.ValuesView putValue(String system, String scope, String scopeId,
                                        String key, Object value) {
        Settings settingsInstance = settings.open(system);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(key, value);
        settingsInstance.write(new Settings.Write(ref, values, List.of()));
        return settingsInstance.values(ref);
    }

    public void deleteValue(String system, String scope, String scopeId, String key) {
        settings.open(system).write(new Settings.Write(
            new Settings.ScopeRef(scope, scopeId), Map.of(), List.of(key)));
    }
}
