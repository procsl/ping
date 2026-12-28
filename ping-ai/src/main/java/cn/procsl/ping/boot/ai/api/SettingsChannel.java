package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.channel.PathVariable;
import cn.procsl.ping.boot.setting.SettingService;
import cn.procsl.ping.boot.setting.Settings;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class SettingsChannel {

    private final SettingService settings;

    public SettingsChannel(SettingService settings) {
        this.settings = settings;
    }

    @Mapping("/v1/ai/settings/{namespace}/definitions")
    public List<Settings.DefinitionView> definitions(@PathVariable("namespace") String namespace) {
        return settings.definitions(namespace);
    }

    @Mapping("/v1/ai/settings/{namespace}/scopes")
    public List<Settings.ScopeView> scopes(@PathVariable("namespace") String namespace) {
        return settings.scopes(namespace);
    }

    @Mapping(value = "/v1/ai/settings/{namespace}/resolved-values", method = "POST")
    public Settings.ResolvedView resolvedValues(@PathVariable("namespace") String namespace,
                                                ResolveRequest request) {
        return settings.resolve(namespace, request == null || request.scopes() == null
            ? List.of() : request.scopes());
    }

    @Mapping("/v1/ai/settings/{namespace}/scopes/{scope}/values")
    public Settings.ValuesView values(@PathVariable("namespace") String namespace,
                                      @PathVariable("scope") String scope,
                                      ScopeIdRequest request) {
        return settings.values(namespace, scope, request == null ? null : request.scopeId());
    }

    @Mapping(value = "/v1/ai/settings/{namespace}/scopes/{scope}/values", method = "PATCH")
    public Settings.ValuesView patchValues(@PathVariable("namespace") String namespace,
                                           @PathVariable("scope") String scope,
                                           WriteRequest request) {
        return settings.patchValues(namespace, scope,
            request == null ? null : request.scopeId(),
            request == null ? Map.of() : request.values(),
            request == null ? List.of() : request.clear());
    }

    @Mapping(value = "/v1/ai/settings/{namespace}/scopes/{scope}/values/{key}", method = "PUT")
    public Settings.ValuesView putValue(@PathVariable("namespace") String namespace,
                                        @PathVariable("scope") String scope,
                                        @PathVariable("key") String key,
                                        ValueRequest request) {
        return settings.putValue(namespace, scope,
            request == null ? null : request.scopeId(),
            key, request == null ? null : request.value());
    }

    @Mapping(value = "/v1/ai/settings/{namespace}/scopes/{scope}/values/{key}", method = "DELETE")
    public void deleteValue(@PathVariable("namespace") String namespace,
                            @PathVariable("scope") String scope,
                            @PathVariable("key") String key,
                            ScopeIdRequest request) {
        settings.deleteValue(namespace, scope,
            request == null ? null : request.scopeId(), key);
    }

    public record ResolveRequest(List<Settings.ScopeRef> scopes) {
    }

    public record ScopeIdRequest(String scopeId) {
    }

    public record WriteRequest(String scopeId, Map<String, Object> values,
                               List<String> clear) {
    }

    public record ValueRequest(String scopeId, Object value) {
    }
}
