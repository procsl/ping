package cn.procsl.ping.boot.setting;

import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/ai/settings/{sys}")
public class SettingsController {

    private final SettingsFactory settings;

    public SettingsController(SettingsFactory settings) {
        this.settings = settings;
    }

    @GetMapping("/definitions")
    public List<Settings.DefinitionView> definitions(@PathVariable String sys) {
        return settings.open(sys).schema();
    }

    @GetMapping("/scopes")
    public List<Settings.ScopeView> scopes(@PathVariable String sys) {
        return settings.open(sys).scopes();
    }

    @GetMapping("/effective")
    public Settings.View effective(@PathVariable String sys,
                                   @RequestParam(value = "scope", required = false) List<String> scopes,
                                   @RequestParam(value = "scope_id", required = false) List<String> scopeIds) {
        List<String> names = scopes == null ? List.of() : scopes;
        List<String> ids = scopeIds == null ? List.of() : scopeIds;
        if (ids.size() > names.size()) {
            throw new IllegalArgumentException("scope_id 数量不能超过 scope");
        }
        List<Settings.ScopeRef> refs = new ArrayList<>(names.size());
        for (int i = 0; i < names.size(); i++) {
            refs.add(new Settings.ScopeRef(names.get(i), i < ids.size() ? ids.get(i) : ""));
        }
        return settings.open(sys).effective(refs);
    }

    @GetMapping("/values")
    public Settings.ValuesView values(@PathVariable String sys,
                                      @RequestParam String scope,
                                      @RequestParam(value = "scope_id", required = false) String scopeId) {
        return settings.open(sys).values(new Settings.ScopeRef(scope, scopeId));
    }

    @PutMapping("/values/{key}")
    public Settings.ValuesView putValue(@PathVariable String sys,
                                        @PathVariable String key,
                                        @RequestParam String scope,
                                        @RequestParam(value = "scope_id", required = false) String scopeId,
                                        @RequestBody(required = false) ValueRequest body) {
        Settings settingsInstance = settings.open(sys);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        Map<String, Object> values = new LinkedHashMap<>();
        values.put(key, body == null ? null : body.value());
        settingsInstance.write(new Settings.Write(ref, values, List.of()));
        return settingsInstance.values(ref);
    }

    @DeleteMapping("/values/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteValue(@PathVariable String sys,
                            @PathVariable String key,
                            @RequestParam String scope,
                            @RequestParam(value = "scope_id", required = false) String scopeId) {
        settings.open(sys).write(new Settings.Write(
            new Settings.ScopeRef(scope, scopeId), Map.of(), List.of(key)));
    }

    @PatchMapping("/values")
    public Settings.ValuesView patchValues(@PathVariable String sys,
                                           @RequestParam String scope,
                                           @RequestParam(value = "scope_id", required = false) String scopeId,
                                           @RequestBody(required = false) PatchRequest body) {
        Settings settingsInstance = settings.open(sys);
        Settings.ScopeRef ref = new Settings.ScopeRef(scope, scopeId);
        settingsInstance.write(new Settings.Write(ref,
            body == null ? Map.of() : body.values(),
            body == null ? List.of() : body.clear()));
        return settingsInstance.values(ref);
    }

    public record ValueRequest(Object value) {
    }

    public record PatchRequest(Map<String, Object> values, List<String> clear) {
    }
}
