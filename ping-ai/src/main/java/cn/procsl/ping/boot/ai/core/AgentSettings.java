package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.setting.Settings;
import cn.procsl.ping.boot.setting.SettingsFactory;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Component
public class AgentSettings {

    public static final String SYSTEM = "ai";
    public static final String SCOPE_GLOBAL = "global";
    public static final String SCOPE_PROJECT = "project";
    public static final String SCOPE_SESSION = "session";

    public static final String AGENT_DEFAULT_ID = "agent.default_id";
    public static final String MODEL_DEFAULT_REF = "model.default_ref";
    public static final String REASONING_EFFORT = "runtime.reasoning_effort";
    public static final String TOOLS_CONFIRMATIONS = "tools.confirmations";
    public static final String PERMISSIONS_RULES = "permissions.rules";

    private final SettingsFactory factory;
    private final String workspaceRoot;
    private final Settings settings;

    public AgentSettings(SettingsFactory factory,
                         @Value("${ping.ai.workspace-root:..}") String workspaceRoot) {
        this.factory = factory;
        this.workspaceRoot = workspaceRoot;
        this.settings = factory.open(SYSTEM);
    }

    @PostConstruct
    public void initialize() {
        settings.registerScopes(List.of(
            new Settings.ScopeSeed(SCOPE_GLOBAL, 0, "全局默认设置"),
            new Settings.ScopeSeed(SCOPE_PROJECT, 1, "项目级覆盖"),
            new Settings.ScopeSeed(SCOPE_SESSION, 2, "会话级覆盖")));
        settings.registerDefinitions(List.of(
            new Settings.DefinitionSeed(AGENT_DEFAULT_ID, Settings.ValueType.LONG.name(),
                "新会话默认使用的 Agent 配置 ID", null),
            new Settings.DefinitionSeed(MODEL_DEFAULT_REF, Settings.ValueType.JSON.name(),
                "新会话默认模型引用，结构为 {config_id, model_name}", null),
            new Settings.DefinitionSeed(REASONING_EFFORT, Settings.ValueType.STRING.name(),
                "模型推理强度：default/none/minimal/low/medium/high/xhigh/max", "default"),
            new Settings.DefinitionSeed(TOOLS_CONFIRMATIONS, Settings.ValueType.JSON.name(),
                "工具调用前确认开关覆盖映射：工具名 -> 是否确认", null),
            new Settings.DefinitionSeed(PERMISSIONS_RULES, Settings.ValueType.JSON.name(),
                "权限规则列表，每项包含 tool、resource、effect", null)));
    }

    public Settings settings() {
        return settings;
    }

    public List<Settings.ScopeRef> sessionScopes(String sessionId) {
        return List.of(
            new Settings.ScopeRef(SCOPE_GLOBAL, ""),
            new Settings.ScopeRef(SCOPE_PROJECT, projectId()),
            new Settings.ScopeRef(SCOPE_SESSION, sessionId));
    }

    public RuntimeSettings runtime(String sessionId) {
        return runtime(sessionScopes(sessionId));
    }

    public RuntimeSettings defaultRuntime() {
        return runtime(List.of(
            new Settings.ScopeRef(SCOPE_GLOBAL, ""),
            new Settings.ScopeRef(SCOPE_PROJECT, projectId())));
    }

    private RuntimeSettings runtime(List<Settings.ScopeRef> scopes) {
        Settings.View view = settings.effective(scopes);
        Map<String, Object> effective = view.effective();
        Long agentId = longValue(effective.get(AGENT_DEFAULT_ID));
        ModelRef modelRef = modelRef(effective.get(MODEL_DEFAULT_REF));
        Object effortValue = effective.get(REASONING_EFFORT);
        String effort = effortValue == null ? null : effortValue.toString().trim();
        if (effort == null || effort.isBlank() || "default".equalsIgnoreCase(effort)) {
            effort = null;
        }
        return new RuntimeSettings(agentId, modelRef, effort);
    }

    public Map<String, Object> sessionOverrides(String sessionId) {
        return settings.values(new Settings.ScopeRef(SCOPE_SESSION, sessionId)).values();
    }

    public Map<String, Object> globalOverrides() {
        return settings.values(new Settings.ScopeRef(SCOPE_GLOBAL, "")).values();
    }

    public void writeGlobal(Map<String, Object> values, List<String> clear) {
        if ((values == null || values.isEmpty()) && (clear == null || clear.isEmpty())) {
            return;
        }
        settings.write(new Settings.Write(
            new Settings.ScopeRef(SCOPE_GLOBAL, ""),
            values == null ? Map.of() : values,
            clear == null ? List.of() : clear));
    }

    public void writeSession(String sessionId, Map<String, Object> values, List<String> clear) {
        if ((values == null || values.isEmpty()) && (clear == null || clear.isEmpty())) {
            return;
        }
        settings.write(new Settings.Write(
            new Settings.ScopeRef(SCOPE_SESSION, sessionId),
            values == null ? Map.of() : values,
            clear == null ? List.of() : clear));
    }

    public void clearSession(String sessionId) {
        Set<String> keys = settings.values(new Settings.ScopeRef(SCOPE_SESSION, sessionId))
            .values().keySet();
        if (!keys.isEmpty()) {
            settings.write(new Settings.Write(
                new Settings.ScopeRef(SCOPE_SESSION, sessionId),
                Map.of(), List.copyOf(keys)));
        }
    }

    public String projectId() {
        if (workspaceRoot == null || workspaceRoot.isBlank()) {
            return "";
        }
        return Path.of(workspaceRoot).toAbsolutePath().normalize().toString();
    }

    public SettingsFactory factory() {
        return factory;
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

    public record ModelRef(Long configId, String modelName) {
    }

    public record RuntimeSettings(Long agentId, ModelRef modelRef, String reasoningEffort) {
    }
}
