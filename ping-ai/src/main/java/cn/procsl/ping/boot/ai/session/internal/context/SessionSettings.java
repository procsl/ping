package cn.procsl.ping.boot.ai.session.internal.context;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.runtime.ModelRef;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.session.SessionRuntimeException;
import cn.procsl.ping.boot.ai.session.command.Configure;
import cn.procsl.ping.boot.ai.session.command.SessionSpec;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

public final class SessionSettings {

    private static final Set<String> CONFIG_KEYS = Set.of(
        RuntimeSettingsResolver.AGENT_DEFAULT_ID, RuntimeSettingsResolver.MODEL_DEFAULT_REF,
        RuntimeSettingsResolver.REASONING_EFFORT, RuntimeSettingsResolver.TOOLS_CONFIRMATIONS,
        RuntimeSettingsResolver.PERMISSIONS_RULES);

    private final RuntimeSettingsResolver settings;
    private final Supplier<String> defaultWorkspaceSupplier;

    public SessionSettings(RuntimeSettingsResolver settings, Supplier<String> defaultWorkspaceSupplier) {
        this.settings = settings;
        this.defaultWorkspaceSupplier = defaultWorkspaceSupplier;
    }

    public Map<String, Object> sessionOverrides(String sessionId) {
        Map<String, Object> values = settings.sessionOverrides(sessionId);
        return values == null ? Map.of() : values;
    }

    public void writeInitial(String sessionId, Map<String, Object> values) {
        if (values != null && !values.isEmpty()) {
            settings.writeSession(sessionId, values, List.of());
        }
    }

    public void clearInitial(String sessionId) {
        settings.clearSession(sessionId);
    }

    public Map<String, Object> specSettings(Map<String, Object> inherited, SessionSpec spec) {
        Map<String, Object> values = new LinkedHashMap<>(inherited == null ? Map.of() : inherited);
        if (spec.agentId() != null) values.put(RuntimeSettingsResolver.AGENT_DEFAULT_ID, spec.agentId());
        if (spec.modelId() != null || StringUtils.hasText(spec.modelName())) {
            values.put(RuntimeSettingsResolver.MODEL_DEFAULT_REF,
                RuntimeSettingsResolver.modelRefValue(spec.modelId(), spec.modelName()));
        }
        if (StringUtils.hasText(spec.reasoningEffort())) {
            values.put(RuntimeSettingsResolver.REASONING_EFFORT, spec.reasoningEffort());
        }
        if (spec.toolConfirmations() != null && !spec.toolConfirmations().isEmpty()) {
            values.put(RuntimeSettingsResolver.TOOLS_CONFIRMATIONS, spec.toolConfirmations());
        }
        if (spec.permissionRules() != null && !spec.permissionRules().isEmpty()) {
            values.put(RuntimeSettingsResolver.PERMISSIONS_RULES,
                PermissionRule.normalizeForStorage(spec.permissionRules()));
        }
        if (StringUtils.hasText(spec.workspaceId())) {
            values.put(Workspaces.SESSION_WORKSPACE_KEY, spec.workspaceId());
        } else if (!values.containsKey(Workspaces.SESSION_WORKSPACE_KEY)) {
            String workspace = defaultWorkspaceSupplier == null ? null : defaultWorkspaceSupplier.get();
            if (workspace != null) values.put(Workspaces.SESSION_WORKSPACE_KEY, workspace);
        }
        return values;
    }

    private static final Set<String> REASONING_EFFORTS = Set.of(
        "default", "none", "minimal", "low", "medium", "high", "xhigh", "max");

    public void configure(String sessionId, Configure command) {
        for (String key : command.values().keySet()) requireConfigKey(key);
        for (String key : command.clear()) requireConfigKey(key);
        Object effort = command.values().get(RuntimeSettingsResolver.REASONING_EFFORT);
        if (effort != null && (!effort.toString().equals("default")
                && !REASONING_EFFORTS.contains(effort.toString()))) {
            throw new SessionRuntimeException("INVALID_CONFIG_VALUE", "不支持的推理强度: " + effort);
        }
        if (!command.values().isEmpty() || !command.clear().isEmpty()) {
            settings.writeSession(sessionId, command.values(), command.clear());
        }
    }

    public ConfigInfo configSummary(String sessionId) {
        RuntimeSnapshot snapshot = Objects.requireNonNull(settings.resolve(sessionId));
        ModelRef ref = snapshot.modelRef();
        Object workspace = sessionOverrides(sessionId).get(Workspaces.SESSION_WORKSPACE_KEY);
        return new ConfigInfo(snapshot.agentId(), ref == null ? null : ref.configId(),
            ref == null ? null : ref.modelName(), snapshot.reasoningEffort(),
            workspace == null ? null : workspace.toString(), snapshot.toolConfirmations());
    }

    private static void requireConfigKey(String key) {
        if (!CONFIG_KEYS.contains(key)) {
            throw new SessionRuntimeException("INVALID_CONFIG_KEY", "不支持的会话配置 key: " + key);
        }
    }

    public record ConfigInfo(Long agentId, Long modelId, String modelName, String reasoningEffort,
                             String workspaceId, Map<String, Boolean> toolConfirmations) {
        public ConfigInfo {
            toolConfirmations = toolConfirmations == null ? Map.of() : Map.copyOf(toolConfirmations);
        }
    }
}
