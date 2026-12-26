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

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/v1/ai/settings/{system}")
public class SettingsController {

    private final SettingService settings;

    public SettingsController(SettingService settings) {
        this.settings = settings;
    }

    @GetMapping("/definitions")
    public List<Settings.DefinitionView> definitions(@PathVariable String system) {
        return settings.definitions(system);
    }

    @GetMapping("/scopes")
    public List<Settings.ScopeView> scopes(@PathVariable String system) {
        return settings.scopes(system);
    }

    @GetMapping("/resolved-values")
    public Settings.ResolvedView resolvedValues(
        @PathVariable String system,
        @RequestParam(value = "scope", required = false) List<String> scopes,
        @RequestParam(value = "scope_id", required = false) List<String> scopeIds) {
        return settings.resolvedValues(system, scopes, scopeIds);
    }

    @GetMapping("/scopes/{scope}/values")
    public Settings.ValuesView values(@PathVariable String system,
                                      @PathVariable String scope,
                                      @RequestParam(value = "scope_id", required = false) String scopeId) {
        return settings.values(system, scope, scopeId);
    }

    @PatchMapping("/scopes/{scope}/values")
    public Settings.ValuesView patchValues(@PathVariable String system,
                                           @PathVariable String scope,
                                           @RequestParam(value = "scope_id", required = false) String scopeId,
                                           @RequestBody(required = false) PatchRequest body) {
        return settings.patchValues(system, scope, scopeId,
            body == null ? Map.of() : body.values(),
            body == null ? List.of() : body.clear());
    }

    @PutMapping("/scopes/{scope}/values/{key}")
    public Settings.ValuesView putValue(@PathVariable String system,
                                        @PathVariable String scope,
                                        @PathVariable String key,
                                        @RequestParam(value = "scope_id", required = false) String scopeId,
                                        @RequestBody(required = false) ValueRequest body) {
        return settings.putValue(system, scope, scopeId, key, body == null ? null : body.value());
    }

    @DeleteMapping("/scopes/{scope}/values/{key}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteValue(@PathVariable String system,
                            @PathVariable String scope,
                            @PathVariable String key,
                            @RequestParam(value = "scope_id", required = false) String scopeId) {
        settings.deleteValue(system, scope, scopeId, key);
    }

    public record ValueRequest(Object value) {
    }

    public record PatchRequest(Map<String, Object> values, List<String> clear) {
    }
}
