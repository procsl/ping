package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.core.AgentSettings;
import cn.procsl.ping.boot.setting.Settings;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

@Component
public class SettingsChannel {

    private final Settings settings;

    public SettingsChannel(AgentSettings agentSettings) {
        this.settings = agentSettings.settings();
    }

    @Mapping(value = "/v1/ai/settings/definitions", method = "GET")
    public List<Settings.DefinitionView> definitions() {
        return settings.schema();
    }

    @Mapping(value = "/v1/ai/settings/scopes", method = "GET")
    public List<Settings.ScopeView> scopes() {
        return settings.scopes();
    }

    @Mapping(value = "/v1/ai/settings/effective", method = "POST")
    public Settings.View effective(EffectiveRequest request) {
        List<Settings.ScopeRef> scopes = request == null || request.scopes() == null
            ? List.of() : request.scopes();
        return settings.effective(scopes);
    }

    @Mapping(value = "/v1/ai/settings/values", method = "GET")
    public Settings.ValuesView values(ScopeRequest request) {
        if (request == null || request.scope() == null) {
            throw new IllegalArgumentException("scope 不能为空");
        }
        return settings.values(request.scope());
    }

    @Mapping(value = "/v1/ai/settings/values", method = "PUT")
    public Settings.ValuesView write(WriteRequest request) {
        if (request == null || request.scope() == null) {
            throw new IllegalArgumentException("scope 不能为空");
        }
        settings.write(new Settings.Write(request.scope(),
            request.values() == null ? Map.of() : request.values(),
            request.clear() == null ? List.of() : request.clear()));
        return settings.values(request.scope());
    }

    public record EffectiveRequest(List<Settings.ScopeRef> scopes) {
    }

    public record ScopeRequest(Settings.ScopeRef scope) {
    }

    public record WriteRequest(Settings.ScopeRef scope, Map<String, Object> values,
                               List<String> clear) {
    }
}
