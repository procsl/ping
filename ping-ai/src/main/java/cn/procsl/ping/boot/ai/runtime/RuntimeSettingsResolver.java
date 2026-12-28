package cn.procsl.ping.boot.ai.runtime;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.setting.Settings;
import cn.procsl.ping.boot.setting.SettingsFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Component
public class RuntimeSettingsResolver {

    public static final String NAMESPACE = "ai";
    public static final String SCOPE_GLOBAL = "global";
    public static final String SCOPE_PROJECT = "project";
    public static final String SCOPE_SESSION = "session";

    public static final String AGENT_DEFAULT_ID = "agent.default_id";
    public static final String MODEL_DEFAULT_REF = "model.default_ref";
    public static final String REASONING_EFFORT = "runtime.reasoning_effort";
    public static final String TOOLS_CONFIRMATIONS = "tools.confirmations";
    public static final String PERMISSIONS_RULES = "permissions.rules";

    private final Settings settings;
    private final AgentConfigService agents;
    private final String workspaceRoot;

    public RuntimeSettingsResolver(SettingsFactory factory,
                                   AgentConfigService agents,
                                   @Value("${ping.ai.workspace-root:..}") String workspaceRoot) {
        this.settings = factory.open(RuntimeSettingsResolver.NAMESPACE);
        this.agents = agents;
        this.workspaceRoot = workspaceRoot;
    }

    public RuntimeSnapshot resolve(String sessionId) {
        return resolve(sessionId, projectId());
    }

    public RuntimeSnapshot resolve(String sessionId, String projectKey) {
        List<Settings.ScopeRef> scopes = sessionScopes(sessionId, projectKey);
        return toSnapshot(settings.resolve(scopes), combinedRules(scopes));
    }

    public RuntimeSnapshot resolveDefault() {
        List<Settings.ScopeRef> scopes = defaultScopes();
        return toSnapshot(settings.resolve(scopes), combinedRules(scopes));
    }

    public List<Settings.ScopeRef> sessionScopes(String sessionId) {
        return sessionScopes(sessionId, projectId());
    }

    public List<Settings.ScopeRef> sessionScopes(String sessionId, String projectKey) {
        return List.of(
            new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_GLOBAL, ""),
            new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_PROJECT,
                projectKey == null || projectKey.isBlank() ? projectId() : projectKey),
            new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_SESSION, sessionId));
    }

    public List<Settings.ScopeRef> defaultScopes() {
        return List.of(
            new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_GLOBAL, ""),
            new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_PROJECT, projectId()));
    }

    public Map<String, Object> sessionOverrides(String sessionId) {
        return settings.values(new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_SESSION, sessionId)).values();
    }

    public Map<String, Object> globalOverrides() {
        return settings.values(new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_GLOBAL, "")).values();
    }

    public void writeGlobal(Map<String, Object> values, List<String> clear) {
        if ((values == null || values.isEmpty()) && (clear == null || clear.isEmpty())) {
            return;
        }
        settings.write(new Settings.Write(
            new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_GLOBAL, ""),
            values == null ? Map.of() : values,
            clear == null ? List.of() : clear));
    }

    public void writeSession(String sessionId, Map<String, Object> values, List<String> clear) {
        if ((values == null || values.isEmpty()) && (clear == null || clear.isEmpty())) {
            return;
        }
        settings.write(new Settings.Write(
            new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_SESSION, sessionId),
            values == null ? Map.of() : values,
            clear == null ? List.of() : clear));
    }

    public void clearSession(String sessionId) {
        Map<String, Object> overrides = sessionOverrides(sessionId);
        if (!overrides.isEmpty()) {
            settings.write(new Settings.Write(
                new Settings.ScopeRef(RuntimeSettingsResolver.SCOPE_SESSION, sessionId),
                Map.of(), List.copyOf(overrides.keySet())));
        }
    }

    public String projectId() {
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            return "";
        }
        return Path.of(workspaceRoot).toAbsolutePath().normalize().toString();
    }

    private RuntimeSnapshot toSnapshot(Settings.ResolvedView view, List<PermissionRule> rules) {
        Map<String, Object> effective = view.values();
        Long agentId = normalizeAgentId(longValue(effective.get(RuntimeSettingsResolver.AGENT_DEFAULT_ID)));
        ModelRef modelRef = modelRef(effective.get(RuntimeSettingsResolver.MODEL_DEFAULT_REF));
        String effort = normalizeEffort(effective.get(RuntimeSettingsResolver.REASONING_EFFORT));
        Map<String, Boolean> confirmations = booleanMap(
            effective.get(RuntimeSettingsResolver.TOOLS_CONFIRMATIONS));
        return new RuntimeSnapshot(agentId, modelRef, effort, confirmations, rules);
    }

    private List<PermissionRule> combinedRules(List<Settings.ScopeRef> scopes) {
        List<PermissionRule> rules = new java.util.ArrayList<>();
        for (Settings.ScopeRef scope : scopes) {
            Map<String, Object> values = settings.values(scope).values();
            rules.addAll(PermissionRule.parseRulesValue(values.get(PERMISSIONS_RULES)));
        }
        return List.copyOf(rules);
    }

    private Long normalizeAgentId(Long configured) {
        if (configured != null && agents.findOrNull(configured) != null) {
            return configured;
        }
        AgentConfig first = agents.findFirst();
        return first == null ? null : first.getId();
    }

    public static Map<String, Object> modelRefValue(Long configId, String modelName) {
        Map<String, Object> value = new LinkedHashMap<>();
        if (configId != null) {
            value.put("config_id", configId);
        }
        if (modelName != null && !modelName.isBlank()) {
            value.put("model_name", modelName);
        }
        return value;
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Long.valueOf(value.toString());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private static String normalizeEffort(Object value) {
        if (value == null) {
            return null;
        }
        String effort = value.toString().trim();
        if (effort.isBlank() || "default".equalsIgnoreCase(effort)) {
            return null;
        }
        return effort;
    }

    @SuppressWarnings("unchecked")
    private static ModelRef modelRef(Object value) {
        if (!(value instanceof Map<?, ?> map)) {
            return null;
        }
        Map<String, Object> source = (Map<String, Object>) map;
        Long configId = longValue(source.get("config_id"));
        Object name = source.get("model_name");
        String modelName = name == null || name.toString().isBlank() ? null : name.toString();
        if (configId == null && modelName == null) {
            return null;
        }
        return new ModelRef(configId, modelName);
    }

    private static Map<String, Boolean> booleanMap(Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            Boolean value = booleanValue(entry.getValue());
            if (value != null) {
                result.put(entry.getKey().toString(), value);
            }
        }
        return result;
    }

    private static Boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) {
                return true;
            }
            if ("false".equalsIgnoreCase(text)) {
                return false;
            }
        }
        return null;
    }
}
