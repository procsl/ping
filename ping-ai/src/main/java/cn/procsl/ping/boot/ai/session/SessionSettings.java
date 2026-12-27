package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.runtime.ModelRef;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.session.SessionManager.CreateCommand;
import cn.procsl.ping.boot.ai.session.SessionManager.Field;
import cn.procsl.ping.boot.ai.session.SessionManager.UpdateCommand;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import cn.procsl.ping.boot.ai.workspace.Workspace;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springframework.ai.session.Session;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

class SessionSettings {

    private static final Set<String> REASONING_EFFORTS = Set.of(
        "none", "minimal", "low", "medium", "high", "xhigh", "max");

    private final SessionStore store;
    private final RuntimeSettingsResolver runtimeSettings;
    private final AgentConfigService agentConfigs;
    private final ToolSettingService toolSettings;
    private final ModelConfigService modelConfigs;
    private final Workspaces workspaces;

    SessionSettings(SessionStore store, RuntimeSettingsResolver runtimeSettings,
                    AgentConfigService agentConfigs, ToolSettingService toolSettings,
                    ModelConfigService modelConfigs, Workspaces workspaces) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.runtimeSettings = Objects.requireNonNull(runtimeSettings, "runtimeSettings 不能为空");
        this.agentConfigs = Objects.requireNonNull(agentConfigs, "agentConfigs 不能为空");
        this.toolSettings = Objects.requireNonNull(toolSettings, "toolSettings 不能为空");
        this.modelConfigs = Objects.requireNonNull(modelConfigs, "modelConfigs 不能为空");
        this.workspaces = Objects.requireNonNull(workspaces, "workspaces 不能为空");
    }

    RuntimeSnapshot snapshot(String sessionId) {
        return runtimeSettings.resolve(sessionId, workspaces.open(workspaceId(sessionId)).projectKey());
    }

    String workspaceId(String sessionId) {
        Object raw = runtimeSettings.sessionOverrides(sessionId).get(Workspaces.SESSION_WORKSPACE_KEY);
        String value = raw == null ? null : raw.toString().trim();
        return value == null || value.isEmpty() ? null : value;
    }

    ToolPermissionPolicy permissionPolicy(RuntimeSnapshot snapshot, List<PermissionRule> extraRules) {
        return toolSettings.policyFor(snapshot, extraRules);
    }

    AgentConfig resolveAgent(RuntimeSnapshot snapshot) {
        Long agentId = snapshot.agentId();
        AgentConfig agent = agentId == null ? null : agentConfigs.findOrNull(agentId);
        return agent != null ? agent : agentConfigs.findFirst();
    }

    Config viewConfig(String sessionId) {
        RuntimeSnapshot snapshot = snapshot(sessionId);
        Map<String, Boolean> confirmations = toolSettings.effectiveConfirmations(snapshot);
        ModelRef modelRef = snapshot.modelRef();
        return new Config(snapshot.agentId(),
            modelRef == null ? null : modelRef.configId(),
            modelRef == null ? null : modelRef.modelName(),
            confirmations, snapshot.reasoningEffort());
    }

    void applyInitial(String sessionId, CreateCommand command) {
        AgentConfig agent = resolveCreateAgent(command.agentId());
        Map<String, Object> values = new LinkedHashMap<>();
        if (agent != null) {
            values.put(RuntimeSettingsResolver.AGENT_DEFAULT_ID, agent.getId());
        }
        if (command.modelId() != null || (command.modelName() != null && !command.modelName().isBlank())) {
            values.put(RuntimeSettingsResolver.MODEL_DEFAULT_REF,
                RuntimeSettingsResolver.modelRefValue(command.modelId(),
                    command.modelName() == null ? null : command.modelName().trim()));
        }
        String effort = normalizeEffort(command.reasoningEffort());
        if (effort != null) {
            values.put(RuntimeSettingsResolver.REASONING_EFFORT, effort);
        }
        if (command.toolConfirmations() != null) {
            Map<String, Boolean> normalized =
                toolSettings.normalizeSessionConfirmations(command.toolConfirmations());
            if (!normalized.isEmpty()) {
                values.put(RuntimeSettingsResolver.TOOLS_CONFIRMATIONS, normalized);
            }
        }
        if (command.permissionRules() != null && !command.permissionRules().isEmpty()) {
            values.put(RuntimeSettingsResolver.PERMISSIONS_RULES,
                PermissionRule.normalizeForStorage(command.permissionRules()));
        }
        Workspace selected = workspaces.open(command.workspaceId());
        values.put(Workspaces.SESSION_WORKSPACE_KEY, selected.id());
        runtimeSettings.writeSession(sessionId, values, List.of());
    }

    void update(String sessionId, UpdateCommand update) {
        store.require(sessionId);
        if (update.has(Field.TITLE)) {
            SessionStore.validateTitle(update.title());
        }
        boolean configTouched = update.hasAnyConfig();
        if (configTouched || Boolean.TRUE.equals(update.archived()) || update.has(Field.PERMISSION_RULES)) {
            store.requireIdle(sessionId);
        }
        RuntimeSnapshot current = snapshot(sessionId);
        ModelRef currentModelRef = current.modelRef();
        Long currentModelId = currentModelRef == null ? null : currentModelRef.configId();
        String currentModelName = currentModelRef == null ? null : currentModelRef.modelName();

        Long nextAgentId = update.has(Field.AGENT_ID) ? update.agentId() : current.agentId();
        if (update.has(Field.AGENT_ID) && nextAgentId != null
                && agentConfigs.findOrNull(nextAgentId) == null) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + nextAgentId);
        }
        Long nextModelId = update.has(Field.MODEL_ID) ? update.modelId() : currentModelId;
        if (configTouched && nextModelId != null && modelConfigs.findOrNull(nextModelId) == null) {
            throw new ServiceException(404, "MODEL_NOT_FOUND", "模型配置不存在: " + nextModelId);
        }
        String nextModelName;
        if (update.has(Field.MODEL_NAME)) {
            nextModelName = normalizeModelName(nextModelId, update.modelName());
        } else if (update.has(Field.MODEL_ID) && !Objects.equals(currentModelId, nextModelId)) {
            nextModelName = null;
        } else {
            nextModelName = normalizeModelName(nextModelId, currentModelName);
        }
        String nextEffort = update.has(Field.REASONING_EFFORT)
            ? normalizeEffort(update.reasoningEffort()) : current.reasoningEffort();

        store.updateMetadata(sessionId, update.has(Field.TITLE) ? update.title() : null,
            update.has(Field.ARCHIVED) ? update.archived() : null);

        Map<String, Object> values = new LinkedHashMap<>();
        List<String> clear = new ArrayList<>();
        if (update.has(Field.AGENT_ID)) {
            if (nextAgentId == null) {
                clear.add(RuntimeSettingsResolver.AGENT_DEFAULT_ID);
            } else {
                values.put(RuntimeSettingsResolver.AGENT_DEFAULT_ID, nextAgentId);
            }
        }
        if (update.has(Field.MODEL_ID) || update.has(Field.MODEL_NAME)) {
            if (nextModelId == null && nextModelName == null) {
                clear.add(RuntimeSettingsResolver.MODEL_DEFAULT_REF);
            } else {
                values.put(RuntimeSettingsResolver.MODEL_DEFAULT_REF,
                    RuntimeSettingsResolver.modelRefValue(nextModelId, nextModelName));
            }
        }
        if (update.has(Field.REASONING_EFFORT)) {
            if (nextEffort == null) {
                clear.add(RuntimeSettingsResolver.REASONING_EFFORT);
            } else {
                values.put(RuntimeSettingsResolver.REASONING_EFFORT, nextEffort);
            }
        }
        if (update.has(Field.TOOL_CONFIRMATIONS) && update.toolConfirmations() != null) {
            Map<String, Boolean> normalized =
                toolSettings.normalizeSessionConfirmations(update.toolConfirmations());
            if (normalized.isEmpty()) {
                clear.add(RuntimeSettingsResolver.TOOLS_CONFIRMATIONS);
            } else {
                values.put(RuntimeSettingsResolver.TOOLS_CONFIRMATIONS, normalized);
            }
        }
        if (update.has(Field.PERMISSION_RULES)) {
            List<Map<String, String>> rules =
                PermissionRule.normalizeForStorage(update.permissionRules());
            if (rules.isEmpty()) {
                clear.add(RuntimeSettingsResolver.PERMISSIONS_RULES);
            } else {
                values.put(RuntimeSettingsResolver.PERMISSIONS_RULES, rules);
            }
        }
        runtimeSettings.writeSession(sessionId, values, clear);
    }

    void copySettings(String sourceSessionId, String branchSessionId) {
        Map<String, Object> copied = new LinkedHashMap<>(runtimeSettings.sessionOverrides(sourceSessionId));
        Long agentId = snapshot(sourceSessionId).agentId();
        if (agentId != null) {
            copied.putIfAbsent(RuntimeSettingsResolver.AGENT_DEFAULT_ID, agentId);
        }
        runtimeSettings.writeSession(branchSessionId, copied, List.of());
    }

    void clearSettings(String sessionId) {
        runtimeSettings.clearSession(sessionId);
    }

    private AgentConfig resolveCreateAgent(Long agentId) {
        if (agentId != null) {
            AgentConfig agent = agentConfigs.findOrNull(agentId);
            if (agent == null) {
                throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + agentId);
            }
            return agent;
        }
        Long defaultAgentId = runtimeSettings.resolveDefault().agentId();
        if (defaultAgentId != null) {
            AgentConfig configured = agentConfigs.findOrNull(defaultAgentId);
            if (configured != null) {
                return configured;
            }
        }
        return agentConfigs.findFirst();
    }

    private static String normalizeEffort(String value) {
        if (value == null || value.isBlank() || "default".equalsIgnoreCase(value.trim())) {
            return null;
        }
        String effort = value.trim().toLowerCase(Locale.ROOT);
        if (!REASONING_EFFORTS.contains(effort)) {
            throw new ServiceException(400, "INVALID_REASONING_EFFORT",
                "思考等级只支持 default/none/minimal/low/medium/high/xhigh/max");
        }
        return effort;
    }

    private static String normalizeModelName(Long modelId, String value) {
        if (modelId == null || value == null || value.isBlank()) {
            return null;
        }
        String modelName = value.trim();
        if (modelName.length() > 200) {
            throw new ServiceException(400, "INVALID_MODEL_NAME", "模型名称长度不能超过 200");
        }
        return modelName;
    }

    record Config(Long agentId, Long modelId, String modelName,
                  Map<String, Boolean> toolConfirmations, String reasoningEffort) {
    }
}
