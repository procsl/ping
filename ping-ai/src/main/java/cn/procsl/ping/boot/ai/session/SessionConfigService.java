package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.config.AgentSettingKeys;
import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.PermissionRuleService;
import cn.procsl.ping.boot.ai.runtime.ModelRef;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import org.springframework.ai.session.Session;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class SessionConfigService {

    private static final Set<String> REASONING_EFFORTS = Set.of(
        "none", "minimal", "low", "medium", "high", "xhigh", "max");

    private final SessionLifecycleService sessionService;
    private final RuntimeSettingsResolver runtimeSettings;
    private final AgentConfigService agentConfigs;
    private final ToolSettingService toolSettings;
    private final PermissionRuleService permissionRules;
    private final ModelConfigService modelConfigs;

    public SessionConfigService(SessionLifecycleService sessionService,
                                RuntimeSettingsResolver runtimeSettings,
                                AgentConfigService agentConfigs,
                                ToolSettingService toolSettings,
                                PermissionRuleService permissionRules,
                                ModelConfigService modelConfigs) {
        this.sessionService = sessionService;
        this.runtimeSettings = runtimeSettings;
        this.agentConfigs = agentConfigs;
        this.toolSettings = toolSettings;
        this.permissionRules = permissionRules;
        this.modelConfigs = modelConfigs;
    }

    public RuntimeSnapshot snapshot(String sessionId) {
        return runtimeSettings == null
            ? new RuntimeSnapshot(null, null, null, Map.of(), List.of())
            : runtimeSettings.resolve(sessionId);
    }

    public ToolPermissionPolicy permissionPolicy(RuntimeSnapshot snapshot) {
        Map<String, Boolean> confirmations = toolSettings == null ? snapshot.toolConfirmations()
            : toolSettings.effectiveConfirmations(snapshot);
        return new ToolPermissionPolicy(snapshot.permissionRules(), confirmations);
    }

    public Long sessionAgentId(String sessionId) {
        sessionService.requireSession(sessionId);
        return snapshot(sessionId).agentId();
    }

    public AgentConfig resolveCreateAgent(Long agentId) {
        if (agentConfigs == null) {
            return null;
        }
        if (agentId == null) {
            Long defaultAgentId = runtimeSettings == null ? null : runtimeSettings.resolveDefault().agentId();
            if (defaultAgentId != null) {
                AgentConfig configured = agentConfigs.findOrNull(defaultAgentId);
                if (configured != null) {
                    return configured;
                }
            }
            return agentConfigs.findFirst();
        }
        AgentConfig agent = agentConfigs.findOrNull(agentId);
        if (agent == null) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + agentId);
        }
        return agent;
    }

    public AgentConfig resolveAgent(Session session) {
        if (agentConfigs == null || session == null) {
            return null;
        }
        return resolveAgent(snapshot(session.id()));
    }

    public AgentConfig resolveAgent(RuntimeSnapshot snapshot) {
        if (agentConfigs == null || snapshot == null) {
            return null;
        }
        Long agentId = snapshot.agentId();
        AgentConfig agent = agentId == null ? null : agentConfigs.findOrNull(agentId);
        return agent != null ? agent : agentConfigs.findFirst();
    }

    public void applyInitialSettings(String sessionId, Long agentId,
                                     Map<String, Object> input,
                                     Map<String, Boolean> toolConfirmations,
                                     List<PermissionRule> rules) {
        if (runtimeSettings == null) {
            return;
        }
        AgentConfig agent = resolveCreateAgent(agentId);
        Map<String, Object> values = new LinkedHashMap<>();
        if (agent != null) {
            values.put(AgentSettingKeys.AGENT_DEFAULT_ID, agent.getId());
        }
        Long modelId = longValue(input == null ? null : input.get(SessionMetadata.MODEL_ID));
        String modelName = stringValue(input == null ? null : input.get(SessionMetadata.MODEL_NAME));
        if (modelId != null || modelName != null) {
            values.put(AgentSettingKeys.MODEL_DEFAULT_REF,
                RuntimeSettingsResolver.modelRefValue(modelId, modelName));
        }
        String effort = normalizeReasoningEffort(stringValue(
            input == null ? null : input.get(SessionMetadata.REASONING_EFFORT)));
        if (effort != null) {
            values.put(AgentSettingKeys.REASONING_EFFORT, effort);
        }
        if (toolConfirmations != null && toolSettings != null) {
            Map<String, Boolean> normalized =
                toolSettings.normalizeSessionConfirmations(toolConfirmations);
            if (!normalized.isEmpty()) {
                values.put(AgentSettingKeys.TOOLS_CONFIRMATIONS, normalized);
            }
        }
        if (rules != null && !rules.isEmpty()) {
            values.put(AgentSettingKeys.PERMISSIONS_RULES,
                PermissionRule.normalizeForStorage(rules));
        }
        runtimeSettings.writeSession(sessionId, values, List.of());
    }

    public SessionConfig sessionConfig(String sessionId) {
        return sessionConfig(sessionService.requireSession(sessionId));
    }

    public SessionConfig sessionConfig(Session session) {
        RuntimeSnapshot snapshot = snapshot(session.id());
        Map<String, Boolean> confirmations = toolSettings == null ? snapshot.toolConfirmations()
            : toolSettings.effectiveConfirmations(snapshot);
        ModelRef modelRef = snapshot.modelRef();
        return new SessionConfig(snapshot.agentId(),
            modelRef == null ? null : modelRef.configId(),
            modelRef == null ? null : modelRef.modelName(),
            confirmations, snapshot.reasoningEffort());
    }

    public SessionConfig updateSessionConfig(String sessionId, Long agentId,
                                             Map<String, Boolean> toolConfirmations) {
        SessionConfig current = sessionConfig(sessionId);
        return updateSessionConfig(sessionId, agentId, current.modelId(),
            current.modelName(), toolConfirmations, current.reasoningEffort());
    }

    public SessionConfig updateSessionConfig(String sessionId, Long agentId,
                                             Long modelId,
                                             Map<String, Boolean> toolConfirmations,
                                             String reasoningEffort) {
        SessionConfig current = sessionConfig(sessionId);
        String modelName = Objects.equals(current.modelId(), modelId) ? current.modelName() : null;
        return updateSessionConfig(sessionId, agentId, modelId, modelName,
            toolConfirmations, reasoningEffort);
    }

    public SessionConfig updateSessionConfig(String sessionId, Long agentId,
                                             Long modelId,
                                             String modelName,
                                             Map<String, Boolean> toolConfirmations,
                                             String reasoningEffort) {
        return sessionConfig(updateSession(sessionId, SessionUpdate.config(
            agentId, modelId, modelName, toolConfirmations, reasoningEffort)));
    }

    public Session updateRunConfig(String sessionId, Long agentId, Long modelId,
                                   String modelName, Boolean archived) {
        Set<String> provided = new java.util.HashSet<>();
        if (agentId != null) {
            provided.add("agentId");
        }
        if (modelId != null) {
            provided.add("modelId");
        }
        if (modelName != null && !modelName.isBlank()) {
            provided.add("modelName");
        }
        if (archived != null) {
            provided.add("archived");
        }
        if (provided.isEmpty()) {
            return sessionService.requireSession(sessionId);
        }
        return updateSession(sessionId, new SessionUpdate(provided, null, agentId, modelId,
            modelName, null, null, archived));
    }

    public Session updateSession(String sessionId, SessionUpdate update) {
        Session session = sessionService.requireSession(sessionId);
        boolean configTouched = update.hasAnyConfig();
        if (configTouched || Boolean.TRUE.equals(update.archived())) {
            sessionService.requireSessionIdle(sessionId);
        }
        RuntimeSnapshot current = snapshot(sessionId);
        Long currentAgentId = current.agentId();
        ModelRef currentModelRef = current.modelRef();
        Long currentModelId = currentModelRef == null ? null : currentModelRef.configId();
        String currentModelName = currentModelRef == null ? null : currentModelRef.modelName();
        String currentEffort = current.reasoningEffort();
        Long nextAgentId = update.has("agentId") ? update.agentId() : currentAgentId;
        if (update.has("agentId") && nextAgentId != null
            && (agentConfigs == null || agentConfigs.findOrNull(nextAgentId) == null)) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + nextAgentId);
        }
        Long nextModelId = update.has("modelId") ? update.modelId() : currentModelId;
        if (configTouched && nextModelId != null
            && (modelConfigs == null || modelConfigs.findOrNull(nextModelId) == null)) {
            throw new ServiceException(404, "MODEL_NOT_FOUND", "模型配置不存在: " + nextModelId);
        }
        String nextModelName;
        if (update.has("modelName")) {
            nextModelName = normalizeModelName(nextModelId, update.modelName());
        } else if (update.has("modelId") && !Objects.equals(currentModelId, nextModelId)) {
            nextModelName = null;
        } else {
            nextModelName = normalizeModelName(nextModelId, currentModelName);
        }
        String nextEffort = update.has("reasoningEffort")
            ? normalizeReasoningEffort(update.reasoningEffort()) : currentEffort;
        if (update.has("title")) {
            SessionLifecycleService.validateSessionTitle(update.title());
        }
        Session saved = sessionService.updateMetadata(sessionId,
            update.has("title") ? update.title() : null,
            update.has("archived") ? update.archived() : null);
        if (configTouched && runtimeSettings != null) {
            Map<String, Object> settingValues = new LinkedHashMap<>();
            List<String> settingClear = new ArrayList<>();
            if (update.has("agentId")) {
                if (nextAgentId == null) {
                    settingClear.add(AgentSettingKeys.AGENT_DEFAULT_ID);
                } else {
                    settingValues.put(AgentSettingKeys.AGENT_DEFAULT_ID, nextAgentId);
                }
            }
            if (update.has("modelId") || update.has("modelName")) {
                if (nextModelId == null && nextModelName == null) {
                    settingClear.add(AgentSettingKeys.MODEL_DEFAULT_REF);
                } else {
                    settingValues.put(AgentSettingKeys.MODEL_DEFAULT_REF,
                        RuntimeSettingsResolver.modelRefValue(nextModelId, nextModelName));
                }
            }
            if (update.has("reasoningEffort")) {
                if (nextEffort == null) {
                    settingClear.add(AgentSettingKeys.REASONING_EFFORT);
                } else {
                    settingValues.put(AgentSettingKeys.REASONING_EFFORT, nextEffort);
                }
            }
            if (update.has("toolConfirmations") && update.toolConfirmations() != null
                && toolSettings != null) {
                Map<String, Boolean> normalized =
                    toolSettings.normalizeSessionConfirmations(update.toolConfirmations());
                if (normalized.isEmpty()) {
                    settingClear.add(AgentSettingKeys.TOOLS_CONFIRMATIONS);
                } else {
                    settingValues.put(AgentSettingKeys.TOOLS_CONFIRMATIONS, normalized);
                }
            }
            runtimeSettings.writeSession(sessionId, settingValues, settingClear);
        }
        return saved;
    }

    public List<PermissionRule> sessionPermissionRules(String sessionId) {
        sessionService.requireSession(sessionId);
        if (permissionRules != null) {
            return permissionRules.sessionRules(sessionId);
        }
        if (runtimeSettings == null) {
            return List.of();
        }
        return PermissionRule.parseRulesValue(
            runtimeSettings.sessionOverrides(sessionId).get(AgentSettingKeys.PERMISSIONS_RULES));
    }

    public Session updatePermissionRules(String sessionId, List<PermissionRule> rules) {
        sessionService.requireSession(sessionId);
        sessionService.requireSessionIdle(sessionId);
        if (permissionRules == null) {
            throw new IllegalStateException("permissionRuleService 未配置");
        }
        permissionRules.updateSessionRules(sessionId, rules);
        return sessionService.requireSession(sessionId);
    }

    public void copySessionSettings(String sourceSessionId, String branchSessionId) {
        if (runtimeSettings == null) {
            return;
        }
        Map<String, Object> sourceOverrides = runtimeSettings.sessionOverrides(sourceSessionId);
        Map<String, Object> copied = new LinkedHashMap<>(sourceOverrides);
        Long agentId = snapshot(sourceSessionId).agentId();
        if (agentId != null) {
            copied.putIfAbsent(AgentSettingKeys.AGENT_DEFAULT_ID, agentId);
        }
        runtimeSettings.writeSession(branchSessionId, copied, List.of());
    }

    public void clearSessionSettings(String sessionId) {
        if (runtimeSettings != null) {
            runtimeSettings.clearSession(sessionId);
        }
    }

    private static String normalizeReasoningEffort(String value) {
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

    private static String stringValue(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() ? null : text;
    }
}
