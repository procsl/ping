package cn.procsl.ping.boot.ai.core;

import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnInProgressException;
import org.springaicommunity.session.turn.TurnNoLongerRunsException;
import org.springaicommunity.session.turn.TurnParkedException;
import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springaicommunity.session.turn.advisor.TurnStoppedException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.time.Duration;
import java.time.Instant;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

/**
 * Agent 会话主流程：基于 Spring AI ChatClient 执行对话、工具审批、暂停恢复与取消。
 */
@Slf4j
@Service
public class SessionManager {

    public static final String INTERRUPTED_METADATA = "ping.ai.interrupted";
    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");
    private static final EventType USAGE_EVENT_TYPE = EventType.of("PING.AI.USAGE");
    private static final EventType INBOX_EVENT_TYPE = EventType.of("PING.AI.INBOX");
    private static final int MAX_INBOX_ITEMS = 50;
    private static final int MAX_MODEL_FILES_PER_MESSAGE = 40;
    private static final String PROMPT_TOKENS = "prompt_tokens";
    private static final String COMPLETION_TOKENS = "completion_tokens";
    private static final String TOTAL_TOKENS = "total_tokens";

    private static final String AGENT_METADATA = "agent";
    private static final String AGENT_METADATA_VALUE = "true";
    public static final String AGENT_ID_METADATA = "agent_id";
    public static final String MODEL_ID_METADATA = "model_id";
    public static final String MODEL_NAME_METADATA = "model_name";
    public static final String REASONING_EFFORT_METADATA = "reasoning_effort";
    private static final Set<String> REASONING_EFFORTS = Set.of(
        "none", "minimal", "low", "medium", "high", "xhigh", "max");
    public static final String TITLE_METADATA = "title";
    public static final String DEFAULT_TITLE = "新会话";
    public static final String ARCHIVED_METADATA = "archived";
    private static final Set<String> CONFIG_UPDATE_FIELDS_SET = Set.of(
        "agentId", "modelId", "modelName", "reasoningEffort", "toolConfirmations");
    private static final List<String> CONFIG_UPDATE_FIELDS = List.of(
        "agentId", "modelId", "modelName", "reasoningEffort", "toolConfirmations");
    private static final int MAX_SESSION_TITLE_LENGTH = 200;
    private static final List<CauseMapping> TURN_ERRORS = List.of(
        new CauseMapping(TurnInProgressException.class, "AGENT_BUSY", "会话正在运行中"),
        new CauseMapping(TurnParkedException.class, "APPROVAL_PENDING", "当前会话正在等待审批"),
        new CauseMapping(TurnNoLongerRunsException.class, "TURN_ENDED", "会话回合已结束"),
        new CauseMapping(TurnStoppedException.class, "TURN_STOPPED", "会话回合已停止")
    );

    private final SessionService sessions;
    private final TurnService turns;
    private final ChatClientFactory chatClients;
    private final AgentConfigService agentConfigs;
    private final ToolSettingService toolSettings;
    private final SessionRepository sessionRepository;
    private final MediaFileService mediaFiles;
    private final ModelConfigService modelConfigs;
    private final ProviderModelService providerModels;
    private final Map<String, List<InboxItem>> inboxCache = new ConcurrentHashMap<>();
    private final Map<String, Object> inboxLocks = new ConcurrentHashMap<>();
    private final Set<String> drainingInbox = ConcurrentHashMap.newKeySet();
    private final Set<String> pausedInbox = ConcurrentHashMap.newKeySet();
    private final Map<String, Sinks.Empty<Void>> cancellations = new ConcurrentHashMap<>();
    private final Map<String, ActiveTurn> activeTurns = new ConcurrentHashMap<>();
    private PermissionRuleService permissionRules;
    private AgentSettings agentSettings;

    @Autowired(required = false)
    public void setPermissionRuleService(PermissionRuleService permissionRules) {
        this.permissionRules = permissionRules;
    }

    @Autowired(required = false)
    public void setAgentSettings(AgentSettings agentSettings) {
        this.agentSettings = agentSettings;
    }

    public SessionManager(ChatModel chatModel, SessionService sessions, TurnService turns,
                          ToolCallingManager tools, List<ToolCallbackProvider> providers) {
        this(sessions, turns,
            new ChatClientFactory(chatModel, null, sessions, tools, providers),
            null, null, null, null);
    }

    public SessionManager(SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository) {
        this(sessions, turns, chatClients, agentConfigs, toolSettings, sessionRepository, null);
    }

    public SessionManager(SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository,
                          MediaFileService mediaFiles) {
        this(sessions, turns, chatClients, agentConfigs, toolSettings, sessionRepository,
            mediaFiles, null, null);
    }

    @Autowired
    public SessionManager(SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository,
                          MediaFileService mediaFiles, ModelConfigService modelConfigs,
                          ProviderModelService providerModels) {
        this.sessions = Objects.requireNonNull(sessions, "sessionService 不能为空");
        this.turns = Objects.requireNonNull(turns, "turnService 不能为空");
        this.chatClients = Objects.requireNonNull(chatClients, "chatClientFactory 不能为空");
        this.agentConfigs = agentConfigs;
        this.toolSettings = toolSettings;
        this.sessionRepository = sessionRepository;
        this.mediaFiles = mediaFiles;
        this.modelConfigs = modelConfigs;
        this.providerModels = providerModels;
    }

    public Session createSession(String title) {
        return createSession(title, null, null);
    }

    public Session createSession(String title, Long agentId) {
        return createSession(title, agentId, null);
    }

    public Session createSession(String title, Long agentId,
                                 Map<String, Boolean> toolConfirmations) {
        return createSession(title, agentId, toolConfirmations, null);
    }

    public Session createSession(String title, Long agentId,
                                 Map<String, Boolean> toolConfirmations,
                                 Map<String, Object> inheritedMetadata) {
        return createSession(title, agentId, toolConfirmations, inheritedMetadata, null, null);
    }

    public Session createSession(String title, Long agentId,
                                 Map<String, Boolean> toolConfirmations,
                                 Map<String, Object> inheritedMetadata,
                                 List<PermissionRule> permissionRules,
                                 Boolean archived) {
        String sessionTitle = title == null || title.isBlank() ? DEFAULT_TITLE : title.trim();
        AgentConfig agent = resolveCreateAgent(agentId);
        boolean settingsBacked = agentSettings != null;
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(AGENT_METADATA, AGENT_METADATA_VALUE);
        metadata.put(TITLE_METADATA, sessionTitle);
        if (agent != null && !settingsBacked) {
            metadata.put(AGENT_ID_METADATA, String.valueOf(agent.getId()));
        }
        Map<String, Boolean> normalizedConfirmations = toolConfirmations != null && toolSettings != null
            ? toolSettings.normalizeSessionConfirmations(toolConfirmations) : Map.of();
        if (!settingsBacked && !normalizedConfirmations.isEmpty()) {
            metadata.put(ToolSettingService.TOOL_CONFIRMATIONS_METADATA, normalizedConfirmations);
        }
        List<PermissionRule> effectiveRules = permissionRules;
        if (settingsBacked && (effectiveRules == null || effectiveRules.isEmpty())
            && inheritedMetadata != null) {
            List<PermissionRule> inheritedRules =
                PermissionRuleService.parseMetadataRules(inheritedMetadata);
            if (!inheritedRules.isEmpty()) {
                effectiveRules = inheritedRules;
            }
        }
        if (!settingsBacked) {
            if (inheritedMetadata != null) {
                for (String key : List.of(MODEL_ID_METADATA, MODEL_NAME_METADATA,
                        REASONING_EFFORT_METADATA, PermissionRuleService.METADATA_KEY)) {
                    Object value = inheritedMetadata.get(key);
                    if (value != null) {
                        metadata.put(key, value);
                    }
                }
            }
            if (effectiveRules != null && !effectiveRules.isEmpty()) {
                metadata.put(PermissionRuleService.METADATA_KEY,
                    PermissionRuleService.normalizeForStorage(effectiveRules));
            }
        }
        if (Boolean.TRUE.equals(archived)) {
            metadata.put(ARCHIVED_METADATA, true);
        }
        Session created = sessions.create(CreateSessionRequest.builder()
            .metadata(metadata)
            .build());
        if (settingsBacked) {
            Map<String, Object> values = new LinkedHashMap<>();
            if (agent != null) {
                values.put(AgentSettings.AGENT_DEFAULT_ID, agent.getId());
            }
            Long modelId = longValue(inheritedMetadata == null ? null
                : inheritedMetadata.get(MODEL_ID_METADATA));
            String modelName = stringValue(inheritedMetadata == null ? null
                : inheritedMetadata.get(MODEL_NAME_METADATA));
            if (modelId != null || modelName != null) {
                values.put(AgentSettings.MODEL_DEFAULT_REF,
                    AgentSettings.modelRefValue(modelId, modelName));
            }
            String effort = normalizeReasoningEffort(stringValue(inheritedMetadata == null ? null
                : inheritedMetadata.get(REASONING_EFFORT_METADATA)));
            if (effort != null) {
                values.put(AgentSettings.REASONING_EFFORT, effort);
            }
            if (!normalizedConfirmations.isEmpty()) {
                values.put(AgentSettings.TOOLS_CONFIRMATIONS, normalizedConfirmations);
            }
            if (effectiveRules != null && !effectiveRules.isEmpty()) {
                values.put(AgentSettings.PERMISSIONS_RULES,
                    PermissionRuleService.normalizeForStorage(effectiveRules));
            }
            agentSettings.writeSession(created.id(), values, List.of());
        }
        return created;
    }

    private AgentConfig resolveCreateAgent(Long agentId) {
        if (agentConfigs == null) {
            return null;
        }
        if (agentId == null) {
            if (agentSettings != null) {
                Long defaultAgentId = agentSettings.defaultRuntime().agentId();
                if (defaultAgentId != null) {
                    AgentConfig configured = agentConfigs.findOrNull(defaultAgentId);
                    if (configured != null) {
                        return configured;
                    }
                }
            }
            return agentConfigs.findDefault();
        }
        AgentConfig agent = agentConfigs.findOrNull(agentId);
        if (agent == null) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + agentId);
        }
        return agent;
    }

    public Long sessionAgentId(String sessionId) {
        return sessionAgentIdOf(requireSession(sessionId));
    }

    private Long sessionAgentIdOf(Session session) {
        if (agentSettings != null) {
            return agentSettings.runtime(session.id()).agentId();
        }
        return agentIdOf(session);
    }

    public static Long agentIdOf(Session session) {
        return longMetadataOf(session, AGENT_ID_METADATA);
    }

    private static Long longMetadataOf(Session session, String key) {
        if (session.metadata() == null) {
            return null;
        }
        return longValue(session.metadata().get(key));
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

    private AgentConfig resolveAgent(Session session) {
        if (agentConfigs == null || session == null) {
            return null;
        }
        Long agentId = sessionAgentIdOf(session);
        AgentConfig agent = agentId == null ? null : agentConfigs.findOrNull(agentId);
        return agent != null ? agent : agentConfigs.findDefault();
    }

    public SessionConfig sessionConfig(String sessionId) {
        return sessionConfig(requireSession(sessionId));
    }

    public SessionConfig sessionConfig(Session session) {
        Map<String, Boolean> confirmations = toolSettings == null ? Map.of()
            : toolSettings.effectiveSessionConfirmations(session.id());
        if (agentSettings != null) {
            AgentSettings.RuntimeSettings runtime = agentSettings.runtime(session.id());
            AgentSettings.ModelRef modelRef = runtime.modelRef();
            return new SessionConfig(runtime.agentId(),
                modelRef == null ? null : modelRef.configId(),
                modelRef == null ? null : modelRef.modelName(),
                confirmations, runtime.reasoningEffort());
        }
        return new SessionConfig(agentIdOf(session), modelIdOf(session), modelNameOf(session),
            confirmations, reasoningEffortOf(session));
    }

    private Long sessionModelIdOf(Session session) {
        if (agentSettings != null) {
            AgentSettings.ModelRef ref = agentSettings.runtime(session.id()).modelRef();
            return ref == null ? null : ref.configId();
        }
        return modelIdOf(session);
    }

    private String sessionModelNameOf(Session session) {
        if (agentSettings != null) {
            AgentSettings.ModelRef ref = agentSettings.runtime(session.id()).modelRef();
            return ref == null ? null : ref.modelName();
        }
        return modelNameOf(session);
    }

    private String sessionReasoningEffortOf(Session session) {
        if (agentSettings != null) {
            return agentSettings.runtime(session.id()).reasoningEffort();
        }
        return reasoningEffortOf(session);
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

    private static Long modelIdOf(Session session) {
        return longMetadataOf(session, MODEL_ID_METADATA);
    }

    private static String modelNameOf(Session session) {
        if (session.metadata() == null || session.metadata().get(MODEL_NAME_METADATA) == null) {
            return null;
        }
        String value = session.metadata().get(MODEL_NAME_METADATA).toString();
        return value.isBlank() ? null : value;
    }

    private static String reasoningEffortOf(Session session) {
        if (session.metadata() == null || session.metadata().get(REASONING_EFFORT_METADATA) == null) {
            return null;
        }
        return session.metadata().get(REASONING_EFFORT_METADATA).toString();
    }

    public Page findAgentSessions(int offset, int limit) {
        List<Session> all = allAgentSessionsSorted();
        int start = Math.min(Math.max(offset, 0), all.size());
        int end = Math.min(start + Math.max(limit, 1), all.size());
        return new Page(all.size(), all.subList(start, end));
    }

    public Session findLatestAgentSession(boolean includeArchived) {
        for (Session session : allAgentSessionsSorted()) {
            if (includeArchived || !isArchived(session)) {
                return session;
            }
        }
        return null;
    }

    public static boolean isArchived(Session session) {
        return session.metadata() != null
            && Boolean.TRUE.equals(session.metadata().get(ARCHIVED_METADATA));
    }

    public List<PermissionRule> sessionPermissionRules(String sessionId) {
        Session session = requireSession(sessionId);
        if (agentSettings != null) {
            if (permissionRules != null) {
                return permissionRules.sessionRules(sessionId);
            }
            return PermissionRuleService.parseRulesValue(
                agentSettings.sessionOverrides(sessionId).get(AgentSettings.PERMISSIONS_RULES));
        }
        return PermissionRuleService.parseMetadataRules(session.metadata());
    }

    public Session updatePermissionRules(String sessionId, List<PermissionRule> rules) {
        requireSession(sessionId);
        requireSessionIdle(sessionId);
        if (agentSettings != null) {
            if (permissionRules != null) {
                permissionRules.updateSessionRules(sessionId, rules);
            } else {
                List<Map<String, String>> stored = PermissionRuleService.normalizeForStorage(rules);
                if (stored.isEmpty()) {
                    agentSettings.writeSession(sessionId, Map.of(),
                        List.of(AgentSettings.PERMISSIONS_RULES));
                } else {
                    agentSettings.writeSession(sessionId,
                        Map.of(AgentSettings.PERMISSIONS_RULES, stored), List.of());
                }
            }
            return requireSession(sessionId);
        }
        if (sessionRepository == null) {
            throw new IllegalStateException("sessionRepository 不能为空");
        }
        Session current = requireSession(sessionId);
        Map<String, Object> metadata = current.metadata() == null
            ? new LinkedHashMap<>() : new LinkedHashMap<>(current.metadata());
        List<Map<String, String>> stored = PermissionRuleService.normalizeForStorage(rules);
        if (stored.isEmpty()) {
            metadata.remove(PermissionRuleService.METADATA_KEY);
        } else {
            metadata.put(PermissionRuleService.METADATA_KEY, stored);
        }
        return sessionRepository.save(Session.builder()
            .id(current.id())
            .createdAt(current.createdAt())
            .expiresAt(current.expiresAt())
            .metadata(metadata)
            .build());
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
            return requireSession(sessionId);
        }
        return updateSession(sessionId, new SessionUpdate(provided, null, agentId, modelId,
            modelName, null, null, archived));
    }

    private List<Session> allAgentSessionsSorted() {
        return sessions.findByMetadata(AGENT_METADATA, AGENT_METADATA_VALUE).stream()
            .sorted(Comparator.comparing(Session::createdAt).reversed())
            .toList();
    }

    public Session findSession(String sessionId) {
        return requireSession(sessionId);
    }

    @Transactional
    public Session updateSession(String sessionId, SessionUpdate update) {
        Session session = requireSession(sessionId);
        boolean configTouched = update.hasAny(CONFIG_UPDATE_FIELDS);
        if (configTouched || Boolean.TRUE.equals(update.archived())) {
            requireSessionIdle(sessionId);
        }
        if (update.has("title")) {
            validateSessionTitle(update.title());
        }
        AgentSettings.RuntimeSettings currentRuntime = agentSettings == null
            ? null : agentSettings.runtime(sessionId);
        Long currentAgentId = currentRuntime != null ? currentRuntime.agentId()
            : agentIdOf(session);
        AgentSettings.ModelRef currentModelRef = currentRuntime == null ? null
            : currentRuntime.modelRef();
        Long currentModelId = currentRuntime != null
            ? (currentModelRef == null ? null : currentModelRef.configId())
            : modelIdOf(session);
        String currentModelName = currentRuntime != null
            ? (currentModelRef == null ? null : currentModelRef.modelName())
            : modelNameOf(session);
        String currentEffort = currentRuntime != null ? currentRuntime.reasoningEffort()
            : reasoningEffortOf(session);
        Long nextAgentId = update.has("agentId") ? update.agentId() : currentAgentId;
        if (update.has("agentId") && nextAgentId != null
            && (agentConfigs == null || agentConfigs.findOrNull(nextAgentId) == null)) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + nextAgentId);
        }
        Long nextModelId = update.has("modelId") ? update.modelId() : currentModelId;
        if (configTouched && nextModelId != null && !chatClients.hasModel(nextModelId)) {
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
        if (sessionRepository == null) {
            throw new IllegalStateException("sessionRepository 不能为空");
        }
        Map<String, Object> metadata = session.metadata() == null
            ? new LinkedHashMap<>() : new LinkedHashMap<>(session.metadata());
        if (update.has("title")) {
            metadata.put(TITLE_METADATA, update.title().trim());
        }
        if (configTouched) {
            if (agentSettings == null) {
                if (nextAgentId == null) {
                    metadata.remove(AGENT_ID_METADATA);
                } else {
                    metadata.put(AGENT_ID_METADATA, String.valueOf(nextAgentId));
                }
                if (nextModelId == null) {
                    metadata.remove(MODEL_ID_METADATA);
                } else {
                    metadata.put(MODEL_ID_METADATA, String.valueOf(nextModelId));
                }
                if (nextModelName == null) {
                    metadata.remove(MODEL_NAME_METADATA);
                } else {
                    metadata.put(MODEL_NAME_METADATA, nextModelName);
                }
                if (nextEffort == null) {
                    metadata.remove(REASONING_EFFORT_METADATA);
                } else {
                    metadata.put(REASONING_EFFORT_METADATA, nextEffort);
                }
            }
            if (agentSettings == null && update.has("toolConfirmations")
                && update.toolConfirmations() != null && toolSettings != null) {
                Map<String, Boolean> normalized =
                    toolSettings.normalizeSessionConfirmations(update.toolConfirmations());
                if (normalized.isEmpty()) {
                    metadata.remove(ToolSettingService.TOOL_CONFIRMATIONS_METADATA);
                } else {
                    metadata.put(ToolSettingService.TOOL_CONFIRMATIONS_METADATA, normalized);
                }
            }
        }
        if (update.has("archived")) {
            if (Boolean.TRUE.equals(update.archived())) {
                metadata.put(ARCHIVED_METADATA, true);
            } else {
                metadata.remove(ARCHIVED_METADATA);
            }
        }
        Session saved = sessionRepository.save(Session.builder()
            .id(session.id())
            .createdAt(session.createdAt())
            .expiresAt(session.expiresAt())
            .metadata(metadata)
            .build());
        if (agentSettings != null && configTouched) {
            Map<String, Object> settingValues = new LinkedHashMap<>();
            List<String> settingClear = new ArrayList<>();
            if (update.has("agentId")) {
                if (nextAgentId == null) {
                    settingClear.add(AgentSettings.AGENT_DEFAULT_ID);
                } else {
                    settingValues.put(AgentSettings.AGENT_DEFAULT_ID, nextAgentId);
                }
            }
            if (update.has("modelId") || update.has("modelName")) {
                if (nextModelId == null && nextModelName == null) {
                    settingClear.add(AgentSettings.MODEL_DEFAULT_REF);
                } else {
                    settingValues.put(AgentSettings.MODEL_DEFAULT_REF,
                        AgentSettings.modelRefValue(nextModelId, nextModelName));
                }
            }
            if (update.has("reasoningEffort")) {
                if (nextEffort == null) {
                    settingClear.add(AgentSettings.REASONING_EFFORT);
                } else {
                    settingValues.put(AgentSettings.REASONING_EFFORT, nextEffort);
                }
            }
            if (update.has("toolConfirmations") && update.toolConfirmations() != null
                && toolSettings != null) {
                Map<String, Boolean> normalized =
                    toolSettings.normalizeSessionConfirmations(update.toolConfirmations());
                if (normalized.isEmpty()) {
                    settingClear.add(AgentSettings.TOOLS_CONFIRMATIONS);
                } else {
                    settingValues.put(AgentSettings.TOOLS_CONFIRMATIONS, normalized);
                }
            }
            agentSettings.writeSession(sessionId, settingValues, settingClear);
        }
        return saved;
    }

    public Session generateSessionTitle(String sessionId) {
        Session session = requireSession(sessionId);
        String text = timelineEvents(sessionId).stream()
            .map(SessionEvent::getMessage)
            .filter(UserMessage.class::isInstance)
            .map(UserMessage.class::cast)
            .map(UserMessage::getText)
            .filter(StringUtils::hasText)
            .findFirst()
            .orElse("");
        String line = text.lines()
            .map(String::trim)
            .filter(StringUtils::hasText)
            .findFirst()
            .map(value -> value.replaceAll("\\s+", " "))
            .orElse("");
        if (line.isEmpty()) {
            return session;
        }
        int length = line.codePointCount(0, line.length());
        int end = line.offsetByCodePoints(0, Math.min(length, 40));
        return updateSession(sessionId, SessionUpdate.titleOnly(line.substring(0, end)));
    }

    private static void validateSessionTitle(String title) {
        if (!StringUtils.hasText(title)) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "title 不能为空");
        }
        if (title.trim().length() > MAX_SESSION_TITLE_LENGTH) {
            throw new ServiceException(400, "INVALID_ARGUMENT",
                "title 长度不能超过 " + MAX_SESSION_TITLE_LENGTH);
        }
    }

    public void deleteSession(String sessionId) {
        SessionState state = state(sessionId);
        if ("RUNNING".equals(state.status()) || state.pendingApproval() != null) {
            throw new ServiceException(409, "SESSION_BUSY",
                "会话正在运行或等待审批，无法删除: " + sessionId);
        }
        inboxCache.remove(sessionId);
        pausedInbox.remove(sessionId);
        if (agentSettings != null) {
            agentSettings.clearSession(sessionId);
        }
        sessions.delete(sessionId);
    }

    public List<HistoryItem> findHistory(String sessionId) {
        requireSession(sessionId);
        return timelineEvents(sessionId).stream()
            .map(SessionManager::toHistoryItem)
            .toList();
    }

    private List<SessionEvent> timelineEvents(String sessionId) {
        EventFilter filter = EventFilter.builder()
            .activeView(true)
            .eventTypes(Set.of(EventType.MESSAGE, ERROR_EVENT_TYPE, USAGE_EVENT_TYPE))
            .build();
        return sessions.getEvents(sessionId, filter);
    }

    private static HistoryItem toHistoryItem(SessionEvent event) {
        if (USAGE_EVENT_TYPE.equals(event.getType())) {
            Map<String, Object> payload = event.getPayload();
            return new HistoryItem(event.getId(), null, null, null,
                new Usage(tokenValue(payload.get(PROMPT_TOKENS)),
                    tokenValue(payload.get(COMPLETION_TOKENS)),
                    tokenValue(payload.get(TOTAL_TOKENS))),
                event.getTimestamp());
        }
        if (ERROR_EVENT_TYPE.equals(event.getType())) {
            Map<String, Object> payload = event.getPayload();
            return new HistoryItem(event.getId(), null,
                payload.get("code") == null ? null : payload.get("code").toString(),
                payload.get("message") == null ? null : payload.get("message").toString(),
                null, event.getTimestamp());
        }
        return new HistoryItem(event.getId(), event.getMessage(), null, null, null,
            event.getTimestamp());
    }

    private static Integer tokenValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value.toString());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    @Transactional
    public Session branch(String sessionId, int userMessageIndex) {
        Session source = requireSession(sessionId);
        requireSessionIdle(sessionId);
        return copySessionToNew(source, prefixEvents(sessionId, userMessageIndex, true));
    }

    @Transactional
    public Session fork(String sessionId) {
        Session source = requireSession(sessionId);
        requireSessionIdle(sessionId);
        return copySessionToNew(source, timelineEvents(sessionId));
    }

    private Session copySessionToNew(Session source, List<SessionEvent> events) {
        AgentConfig sourceAgent = resolveAgent(source);
        Map<String, Boolean> sourceConfirmations = toolSettings == null ? null
            : toolSettings.sessionOverrides(source.id());
        List<PermissionRule> sourceRules = sessionPermissionRules(source.id());
        Map<String, Object> inherited = source.metadata() == null
            ? Map.of() : source.metadata();
        Session branch = createSession(branchTitle(source),
            sourceAgent == null ? null : sourceAgent.getId(), sourceConfirmations, inherited,
            sourceRules, null);
        if (agentSettings != null) {
            Map<String, Object> sourceOverrides = agentSettings.sessionOverrides(source.id());
            Map<String, Object> copied = new LinkedHashMap<>();
            for (String key : List.of(AgentSettings.AGENT_DEFAULT_ID,
                    AgentSettings.MODEL_DEFAULT_REF, AgentSettings.REASONING_EFFORT)) {
                if (sourceOverrides.containsKey(key)) {
                    copied.put(key, sourceOverrides.get(key));
                }
            }
            agentSettings.writeSession(branch.id(), copied, List.of());
        }
        copyEvents(branch.id(), events);
        return branch;
    }

    @Transactional
    public void rewind(String sessionId, int userMessageIndex) {
        Session source = requireSession(sessionId);
        requireSessionIdle(sessionId);
        List<SessionEvent> prefix = prefixEvents(sessionId, userMessageIndex, false);
        Map<String, Object> metadata = source.metadata() == null
            ? new LinkedHashMap<>(Map.of(
                AGENT_METADATA, AGENT_METADATA_VALUE,
                TITLE_METADATA, DEFAULT_TITLE))
            : new LinkedHashMap<>(source.metadata());
        sessions.delete(sessionId);
        inboxCache.remove(sessionId);
        if (sessionRepository != null) {
            sessionRepository.save(Session.builder()
                .id(sessionId)
                .createdAt(source.createdAt())
                .expiresAt(source.expiresAt())
                .metadata(metadata)
                .build());
        } else {
            sessions.create(CreateSessionRequest.builder()
                .id(sessionId)
                .metadata(metadata)
                .build());
        }
        copyEvents(sessionId, prefix);
    }

    private void requireSessionIdle(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        if (status.isRunning() || status.isParked()) {
            throw new ServiceException(409, "SESSION_BUSY",
                "会话正在运行或等待审批，无法操作: " + sessionId);
        }
    }

    private List<SessionEvent> prefixEvents(String sessionId, int userMessageIndex,
                                            boolean includeTarget) {
        if (userMessageIndex < 0) {
            throw new ServiceException(400, "INVALID_ARGUMENT",
                "userMessageIndex 不能小于 0");
        }
        List<SessionEvent> prefix = new ArrayList<>();
        int index = 0;
        for (SessionEvent event : timelineEvents(sessionId)) {
            if (event.hasMessage() && event.getMessage() instanceof UserMessage) {
                if (index == userMessageIndex) {
                    if (includeTarget) {
                        prefix.add(event);
                    }
                    return prefix;
                }
                index++;
            }
            prefix.add(event);
        }
        throw new ServiceException(404, "MESSAGE_NOT_FOUND",
            "消息不存在: " + userMessageIndex);
    }

    private void copyEvents(String targetSessionId, List<SessionEvent> events) {
        for (SessionEvent event : events) {
            SessionEvent.Builder builder = SessionEvent.builder()
                .sessionId(targetSessionId)
                .type(event.getType())
                .timestamp(event.getTimestamp())
                .metadata(event.getMetadata());
            if (event.hasMessage()) {
                builder.message(event.getMessage());
            } else {
                builder.payload(event.getPayload());
            }
            sessions.appendEvent(builder.build());
        }
    }

    private static String branchTitle(Session source) {
        String title = source.metadata() == null
            ? null : Objects.toString(source.metadata().get(TITLE_METADATA), null);
        return (title == null || title.isBlank() ? DEFAULT_TITLE : title) + " · 分支";
    }

    public Flux<StreamEvent> chat(String sessionId, String text) {
        return chat(sessionId, text, null);
    }

    public Flux<StreamEvent> chat(String sessionId, String text, List<String> fileIds) {
        return chat(sessionId, text, fileIds, null);
    }

    public Flux<StreamEvent> chat(String sessionId, String text, List<String> fileIds,
                                  List<String> modelFileIds) {
        requireSession(sessionId);
        if (mediaFiles == null && ((fileIds != null && !fileIds.isEmpty())
            || (modelFileIds != null && !modelFileIds.isEmpty()))) {
            throw new IllegalStateException("mediaFileService 未配置");
        }
        List<String> attachments = mediaFiles == null ? List.of() : mediaFiles.validateForModel(fileIds);
        List<String> modelAttachments = mediaFiles == null ? List.of()
            : mediaFiles.validateForModel(modelFileIds, MAX_MODEL_FILES_PER_MESSAGE);
        if (!StringUtils.hasText(text) && attachments.isEmpty() && modelAttachments.isEmpty()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "text 和 file_ids 不能同时为空");
        }
        if (turns.status(sessionId).isRunning()) {
            throw new ServiceException(409, "AGENT_BUSY", "会话正在运行中: " + sessionId);
        }
        pausedInbox.remove(sessionId);
        return execute(TurnInvocation.start(sessionId, text, attachments, modelAttachments));
    }

    public Flux<StreamEvent> decide(String sessionId, String questionId, List<ToolDecision> decisions) {
        requireSession(sessionId);
        requireQuestionId(questionId);
        requireDecisions(decisions);
        SessionEvent pending = requirePendingApproval(sessionId);
        if (!pending.getId().equals(questionId)) {
            throw new ServiceException(409, "APPROVAL_EXPIRED", "审批问题已失效: " + questionId);
        }
        ToolConfirmationQuestion question = ToolConfirmationQuestion.from(pending);
        ToolCallDecisions decisionSet = toDecisions(question, decisions);
        return execute(TurnInvocation.resume(sessionId, decisionSet));
    }

    private static void requireQuestionId(String questionId) {
        if (questionId == null || questionId.isBlank()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "questionId 不能为空");
        }
    }

    private static void requireDecisions(List<ToolDecision> decisions) {
        if (decisions == null) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "decisions 不能为空");
        }
    }

    private SessionEvent requirePendingApproval(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        if (!status.isParked()) {
            throw new ServiceException(409, "NOT_WAITING_APPROVAL",
                "会话当前不在等待审批状态: " + sessionId);
        }
        SessionEvent pending = turns.pendingQuestion(sessionId);
        if (pending == null) {
            throw new ServiceException(409, "APPROVAL_EXPIRED", "缺少待审批问题: " + sessionId);
        }
        return pending;
    }

    public SessionState state(String sessionId) {
        requireSession(sessionId);
        TurnStatus status = turns.status(sessionId);
        PendingApproval pending = status.isParked()
            ? pendingApproval(sessionId) : null;
        StopReason stopReason = status.stopReason();
        return new SessionState(status.status().name(),
            stopReason == null ? null : stopReason.name(), pending);
    }

    private PendingApproval pendingApproval(String sessionId) {
        SessionEvent event = turns.pendingQuestion(sessionId);
        if (event == null) {
            return null;
        }
        ToolConfirmationQuestion question = ToolConfirmationQuestion.from(event);
        List<ApprovalToolCall> calls = question.toolCalls().stream()
            .map(call -> new ApprovalToolCall(call.key(), call.name(),
                call.arguments(), call.awaitingDecision()))
            .toList();
        return new PendingApproval(event.getId(), calls);
    }

    public void cancel(String sessionId) {
        requireSession(sessionId);
        TurnStatus status = turns.status(sessionId);
        if (status.isParked()) {
            throw new ServiceException(409, "APPROVAL_PENDING",
                "当前会话正在等待审批，请提交拒绝决定或发送新消息");
        }
        pausedInbox.add(sessionId);
        promoteSteersToQueue(sessionId);
        if (status.isRunning()) {
            turns.stop(sessionId, "用户取消");
        }
        notifyCancellation(sessionId);
    }

    private void notifyCancellation(String sessionId) {
        Sinks.Empty<Void> cancellation = cancellations.get(sessionId);
        if (cancellation != null) {
            cancellation.tryEmitEmpty();
        }
    }

    private Flux<StreamEvent> execute(TurnInvocation invocation) {
        String sessionId = invocation.sessionId();
        Sinks.Empty<Void> cancellation = registerCancellation(sessionId);
        AtomicReference<ActiveTurn> activeRef = new AtomicReference<>();
        Flux<StreamEvent> events = Flux.defer(() -> stream(invocation))
            .onErrorResume(error -> mapError(error, sessionId))
            .takeUntilOther(cancellation.asMono())
            .doFinally(signal -> {
                cancellations.remove(sessionId, cancellation);
                ActiveTurn active = activeRef.get();
                if (active != null) {
                    activeTurns.remove(sessionId, active);
                }
                scheduleInboxDrainCheck(sessionId);
            })
            .cache();
        ActiveTurn active = new ActiveTurn(events);
        activeRef.set(active);
        if (activeTurns.putIfAbsent(sessionId, active) != null) {
            cancellations.remove(sessionId, cancellation);
            throw new ServiceException(409, "AGENT_BUSY", "会话正在运行中: " + sessionId);
        }
        return events;
    }

    public Flux<StreamEvent> resume(String sessionId, long offset) {
        requireSession(sessionId);
        ActiveTurn active = activeTurns.get(sessionId);
        if (active == null) {
            return Flux.empty();
        }
        return active.events().skip(Math.max(0L, offset));
    }

    private Sinks.Empty<Void> registerCancellation(String sessionId) {
        Sinks.Empty<Void> cancellation = Sinks.empty();
        if (cancellations.putIfAbsent(sessionId, cancellation) != null) {
            throw new ServiceException(409, "AGENT_BUSY",
                "会话正在运行中: " + sessionId);
        }
        return cancellation;
    }

    private Flux<StreamEvent> mapError(Throwable error, String sessionId) {
        ServiceException serviceError = toServiceException(error, sessionId);
        if (serviceError != null) {
            recordError(sessionId, serviceError.getCode(), serviceError.getMessage());
            return Flux.error(serviceError);
        }
        StreamEvent errorEvent = EventMapper.error(error);
        recordError(sessionId, "AGENT_ERROR", String.valueOf(errorEvent.payload().get("message")));
        return Flux.just(errorEvent);
    }

    private void recordUsage(String sessionId, StreamEvent event) {
        if (!EventMapper.USAGE.equals(event.type())) {
            return;
        }
        try {
            sessions.appendEvent(SessionEvent.builder()
                .sessionId(sessionId)
                .type(USAGE_EVENT_TYPE)
                .payload(event.payload())
                .build());
        } catch (RuntimeException error) {
            log.warn("保存会话 usage 事件失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    private void recordError(String sessionId, String code, String message) {
        try {
            sessions.appendEvent(SessionEvent.builder()
                .sessionId(sessionId)
                .type(ERROR_EVENT_TYPE)
                .payload(Map.of(
                    "code", code == null || code.isBlank() ? "AGENT_ERROR" : code,
                    "message", message == null || message.isBlank() ? "未知错误" : message))
                .build());
        } catch (RuntimeException error) {
            log.warn("保存会话错误事件失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    private Flux<StreamEvent> stream(TurnInvocation invocation) {
        String sessionId = invocation.sessionId();
        Sinks.Many<StreamEvent> toolEvents = Sinks.many().multicast().onBackpressureBuffer();
        StreamState state = new StreamState();
        ChatClient.ChatClientRequestSpec spec = buildRequest(invocation, toolEvents);
        Flux<StreamEvent> modelEvents = spec.stream().chatClientResponse()
            .concatMapIterable(response -> mapChunk(response, state))
            .doFinally(signal -> toolEvents.tryEmitComplete());
        return Flux.merge(toolEvents.asFlux(), modelEvents)
            .doOnNext(event -> recordUsage(sessionId, event))
            .concatWith(Flux.defer(() -> Flux.fromIterable(tailEvents(sessionId, state))));
    }

    private ChatClient.ChatClientRequestSpec buildRequest(
        TurnInvocation invocation, Sinks.Many<StreamEvent> toolEvents) {
        String sessionId = invocation.sessionId();
        String text = invocation.text();
        ToolCallDecisions resumeDecisions = invocation.resumeDecisions();
        boolean newTurn = invocation.newTurn();
        List<String> fileIds = invocation.fileIds();
        List<String> modelFileIds = invocation.modelFileIds();
        ChatClient chatClient;
        ToolPermissionPolicy policy = permissionPolicyOf(sessionId);
        if (sessionRepository == null) {
            chatClient = chatClients.create(null, policy, toolEvents);
        } else {
            Session session = requireSession(sessionId);
            chatClient = chatClients.create(resolveAgent(session), sessionModelIdOf(session),
                sessionModelNameOf(session), sessionReasoningEffortOf(session), policy, toolEvents);
        }
        ChatClient.ChatClientRequestSpec spec = chatClient.prompt();
        if (newTurn) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (fileIds != null && !fileIds.isEmpty()) {
                metadata.put(MediaFileService.FILE_IDS_METADATA, fileIds);
            }
            if (modelFileIds != null && !modelFileIds.isEmpty() && !modelFileIds.equals(fileIds)) {
                metadata.put(MediaFileService.MODEL_FILE_IDS_METADATA, List.copyOf(modelFileIds));
            }
            UserMessage userMessage = UserMessage.builder()
                .text(text == null ? "" : text)
                .metadata(metadata)
                .build();
            spec.messages(List.of(userMessage));
            spec.advisors(SessionAdvisors.session(sessionId));
        } else {
            spec.advisors(TurnStatusAdvisor.decisions(sessionId, resumeDecisions));
        }
        PartialReplyAdvisor partialReply = new PartialReplyAdvisor(sessions, sessionId);
        spec.advisors(advisors -> {
            advisors.advisors(partialReply);
            advisors.advisors(new SteerInjectionAdvisor(() -> admitSteers(sessionId, toolEvents)));
            if (mediaFiles != null) {
                advisors.advisors(new MediaHydrationAdvisor(mediaFiles, inputModalitiesOf(sessionId)));
            }
        });
        return spec;
    }

    public List<InboxItem> inbox(String sessionId) {
        requireSession(sessionId);
        synchronized (inboxLock(sessionId)) {
            return List.copyOf(loadInboxLocked(sessionId));
        }
    }

    public List<InboxItem> addInbox(String sessionId, String text, List<String> fileIds,
                                    List<String> modelFileIds, String delivery, boolean first) {
        requireSession(sessionId);
        List<String> attachments = mediaFiles != null ? mediaFiles.validateForModel(fileIds) : List.of();
        List<String> modelAttachments = mediaFiles != null && modelFileIds != null
            ? mediaFiles.validateForModel(modelFileIds, MAX_MODEL_FILES_PER_MESSAGE) : List.of();
        if (!StringUtils.hasText(text) && attachments.isEmpty()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "提示词和附件不能同时为空");
        }
        boolean busy = isSessionBusy(sessionId);
        String mode = InboxItem.DELIVERY_STEER.equalsIgnoreCase(delivery) && busy
            ? InboxItem.DELIVERY_STEER : InboxItem.DELIVERY_QUEUE;
        pausedInbox.remove(sessionId);
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> list = new ArrayList<>(loadInboxLocked(sessionId));
            if (list.size() >= MAX_INBOX_ITEMS) {
                throw new ServiceException(400, "INVALID_ARGUMENT", "排队消息已达上限（" + MAX_INBOX_ITEMS + " 条）");
            }
            InboxItem item = InboxItem.of(text, attachments, modelAttachments, mode);
            if (InboxItem.DELIVERY_QUEUE.equals(mode)) {
                int insertAt = list.size();
                for (int i = 0; i < list.size(); i++) {
                    if (InboxItem.DELIVERY_QUEUE.equals(list.get(i).delivery())) {
                        insertAt = i;
                        if (!first) {
                            while (insertAt < list.size()
                                && InboxItem.DELIVERY_QUEUE.equals(list.get(insertAt).delivery())) {
                                insertAt++;
                            }
                        }
                        break;
                    }
                }
                list.add(insertAt, item);
            } else {
                list.add(item);
            }
            inboxCache.put(sessionId, List.copyOf(list));
            saveInboxSnapshot(sessionId, list);
        }
        if (InboxItem.DELIVERY_QUEUE.equals(mode)) {
            ensureInboxDrain(sessionId);
        }
        return inbox(sessionId);
    }

    public List<InboxItem> inboxAction(String sessionId, String itemId, String action,
                                       List<String> orderedIds) {
        requireSession(sessionId);
        boolean changedDelivery = false;
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> list = new ArrayList<>(loadInboxLocked(sessionId));
            int index = -1;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id().equals(itemId)) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                return List.copyOf(list);
            }
            InboxItem target = list.get(index);
            switch (action == null ? "" : action) {
                case "remove", "undo" -> list.remove(index);
                case "to_queue" -> {
                    list.remove(index);
                    list.add(firstQueueIndex(list), target.withDelivery(InboxItem.DELIVERY_QUEUE));
                    changedDelivery = true;
                }
                case "steer_now" -> {
                    pausedInbox.remove(sessionId);
                    list.remove(index);
                    if (isSessionBusy(sessionId)) {
                        list.add(target.withDelivery(InboxItem.DELIVERY_STEER));
                        changedDelivery = true;
                    } else {
                        list.add(firstQueueIndex(list), target.withDelivery(InboxItem.DELIVERY_QUEUE));
                        changedDelivery = true;
                    }
                }
                case "reorder" -> {
                    if (orderedIds != null && !orderedIds.isEmpty()) {
                        Map<String, InboxItem> queueById = new LinkedHashMap<>();
                        for (InboxItem item : list) {
                            if (InboxItem.DELIVERY_QUEUE.equals(item.delivery())) {
                                queueById.put(item.id(), item);
                            }
                        }
                        List<InboxItem> ordered = new ArrayList<>();
                        for (String id : orderedIds) {
                            InboxItem item = queueById.remove(id);
                            if (item != null) {
                                ordered.add(item);
                            }
                        }
                        ordered.addAll(queueById.values());
                        int cursor = 0;
                        for (int i = 0; i < list.size(); i++) {
                            if (InboxItem.DELIVERY_QUEUE.equals(list.get(i).delivery())) {
                                list.set(i, ordered.get(cursor++));
                            }
                        }
                    }
                }
                default -> throw new ServiceException(400, "INVALID_ARGUMENT", "不支持的队列操作: " + action);
            }
            inboxCache.put(sessionId, List.copyOf(list));
            saveInboxSnapshot(sessionId, list);
        }
        if (changedDelivery || "steer_now".equals(action)) {
            ensureInboxDrain(sessionId);
        }
        return inbox(sessionId);
    }

    private static int firstQueueIndex(List<InboxItem> list) {
        for (int i = 0; i < list.size(); i++) {
            if (InboxItem.DELIVERY_QUEUE.equals(list.get(i).delivery())) {
                return i;
            }
        }
        return list.size();
    }

    private Object inboxLock(String sessionId) {
        return inboxLocks.computeIfAbsent(sessionId, id -> new Object());
    }

    private List<InboxItem> loadInboxLocked(String sessionId) {
        List<InboxItem> cached = inboxCache.get(sessionId);
        if (cached != null) {
            return cached;
        }
        List<InboxItem> loaded = new ArrayList<>();
        List<org.springframework.ai.session.SessionEvent> events = sessions.getEvents(sessionId,
            EventFilter.builder()
                .eventTypes(Set.of(INBOX_EVENT_TYPE)).lastN(1).build());
        for (org.springframework.ai.session.SessionEvent event : events) {
            if (event.getPayload() != null
                && event.getPayload().get("items") instanceof List<?> rawList) {
                for (Object entry : rawList) {
                    if (entry instanceof Map<?, ?> map) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                        loaded.add(InboxItem.fromMap(copy));
                    }
                }
            }
        }
        List<InboxItem> immutable = List.copyOf(loaded);
        inboxCache.put(sessionId, immutable);
        return immutable;
    }

    private void saveInboxSnapshot(String sessionId, List<InboxItem> items) {
        try {
            sessions.appendEvent(org.springframework.ai.session.SessionEvent.builder()
                .sessionId(sessionId)
                .type(INBOX_EVENT_TYPE)
                .payload(Map.of("items", items.stream().map(InboxItem::toMap).toList()))
                .build());
        } catch (RuntimeException error) {
            log.warn("保存会话收件箱快照失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    private boolean isSessionBusy(String sessionId) {
        if (activeTurns.containsKey(sessionId)) {
            return true;
        }
        try {
            TurnStatus status = turns.status(sessionId);
            return status != null && (status.isRunning() || status.isParked());
        } catch (RuntimeException error) {
            return false;
        }
    }

    private List<Message> admitSteers(String sessionId, Sinks.Many<StreamEvent> toolEvents) {
        try {
            return doAdmitSteers(sessionId, toolEvents);
        } catch (RuntimeException error) {
            log.warn("注入会话引导消息失败 sessionId={}: {}", sessionId, error.getMessage());
            return List.of();
        }
    }

    private List<Message> doAdmitSteers(String sessionId, Sinks.Many<StreamEvent> toolEvents) {
        List<InboxItem> admitted = new ArrayList<>();
        List<UserMessage> messages = new ArrayList<>();
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> current = loadInboxLocked(sessionId);
            List<InboxItem> steers = current.stream()
                .filter(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()))
                .toList();
            if (steers.isEmpty()) {
                return List.of();
            }
            for (InboxItem item : steers) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                if (!item.fileIds().isEmpty()) {
                    metadata.put(MediaFileService.FILE_IDS_METADATA, item.fileIds());
                }
                if (!item.modelFileIds().isEmpty()
                    && !item.modelFileIds().equals(item.fileIds())) {
                    metadata.put(MediaFileService.MODEL_FILE_IDS_METADATA, item.modelFileIds());
                }
                UserMessage message = UserMessage.builder()
                    .text(item.text())
                    .metadata(metadata)
                    .build();
                try {
                    sessions.appendEvent(org.springframework.ai.session.SessionEvent.builder()
                        .sessionId(sessionId).message(message).build());
                    messages.add(message);
                    admitted.add(item);
                } catch (RuntimeException error) {
                    log.warn("落库引导消息失败, sessionId={}: {}", sessionId, error.getMessage());
                }
            }
            if (messages.isEmpty()) {
                return List.of();
            }
            Set<String> admittedIds = admitted.stream().map(InboxItem::id).collect(Collectors.toSet());
            List<InboxItem> next = current.stream()
                .filter(item -> !admittedIds.contains(item.id()))
                .toList();
            inboxCache.put(sessionId, List.copyOf(next));
            saveInboxSnapshot(sessionId, next);
        }
        if (toolEvents != null) {
            emitToolEvent(toolEvents, StreamEvent.of("inbox.changed", Map.of("count", admitted.size())));
            for (InboxItem item : admitted) {
                Map<String, Object> payload = new LinkedHashMap<>(item.toMap());
                payload.put("attachments", mediaFiles == null ? List.of()
                    : mediaFiles.describe(item.fileIds()).stream()
                        .map(f -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", f.id());
                            m.put("name", f.name());
                            m.put("content_type", f.contentType());
                            m.put("size", f.size());
                            return m;
                        }).toList());
                emitToolEvent(toolEvents, StreamEvent.of("inbox.steered", Map.of("item", payload)));
            }
        }
        return List.copyOf(messages);
    }

    private void promoteSteersToQueue(String sessionId) {
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> current = new ArrayList<>(loadInboxLocked(sessionId));
            boolean hasSteer = current.stream()
                .anyMatch(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()));
            if (!hasSteer) {
                return;
            }
            List<InboxItem> steers = current.stream()
                .filter(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()))
                .map(item -> item.withDelivery(InboxItem.DELIVERY_QUEUE))
                .toList();
            List<InboxItem> queues = current.stream()
                .filter(item -> !InboxItem.DELIVERY_STEER.equals(item.delivery()))
                .toList();
            List<InboxItem> merged = new ArrayList<>();
            merged.addAll(steers);
            merged.addAll(queues);
            inboxCache.put(sessionId, List.copyOf(merged));
            saveInboxSnapshot(sessionId, merged);
        }
    }

    private void scheduleInboxDrainCheck(String sessionId) {
        Thread.startVirtualThread(() -> ensureInboxDrain(sessionId));
    }

    private void ensureInboxDrain(String sessionId) {
        if (pausedInbox.contains(sessionId)) {
            return;
        }
        if (!drainingInbox.add(sessionId)) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                runInboxDrainLoop(sessionId);
            } catch (Exception error) {
                log.debug("队列派发结束 sessionId={}: {}", sessionId, error.getMessage());
            } finally {
                drainingInbox.remove(sessionId);
                boolean restart = false;
                try {
                    synchronized (inboxLock(sessionId)) {
                        restart = !pausedInbox.contains(sessionId)
                            && (loadInboxLocked(sessionId).stream()
                                .anyMatch(item -> InboxItem.DELIVERY_QUEUE.equals(item.delivery()))
                                || (!isSessionBusy(sessionId) && loadInboxLocked(sessionId).stream()
                                    .anyMatch(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()))));
                    }
                } catch (RuntimeException error) {
                    log.debug("检查会话收件箱续跑跳过 sessionId={}: {}", sessionId, error.getMessage());
                }
                if (restart) {
                    ensureInboxDrain(sessionId);
                }
            }
        });
    }

    private void runInboxDrainLoop(String sessionId) throws InterruptedException {
        long maxDeadline = System.currentTimeMillis() + 6 * 60 * 60 * 1000L;
        while (System.currentTimeMillis() < maxDeadline) {
            if (pausedInbox.contains(sessionId)) {
                return;
            }
            if (isSessionBusy(sessionId)) {
                Thread.sleep(200);
                continue;
            }
            promoteSteersToQueue(sessionId);
            InboxItem next;
            synchronized (inboxLock(sessionId)) {
                if (pausedInbox.contains(sessionId)) {
                    return;
                }
                List<InboxItem> current = loadInboxLocked(sessionId);
                Optional<InboxItem> found = current.stream()
                    .filter(item -> InboxItem.DELIVERY_QUEUE.equals(item.delivery()))
                    .findFirst();
                if (found.isEmpty()) {
                    return;
                }
                next = found.get();
                final String claimedId = next.id();
                List<InboxItem> remaining = current.stream()
                    .filter(item -> !item.id().equals(claimedId))
                    .toList();
                inboxCache.put(sessionId, remaining);
                saveInboxSnapshot(sessionId, remaining);
            }
            try {
                Flux<StreamEvent> turn = execute(TurnInvocation.start(
                    sessionId, next.text(), next.fileIds(), next.modelFileIds()));
                turn.then().block(Duration.ofMinutes(30));
            } catch (RuntimeException error) {
                String code = error instanceof ServiceException se ? se.getCode() : "";
                if ("AGENT_BUSY".equals(code) || "APPROVAL_PENDING".equals(code)) {
                    synchronized (inboxLock(sessionId)) {
                        List<InboxItem> current = new ArrayList<>(loadInboxLocked(sessionId));
                        if (current.stream().noneMatch(i -> i.id().equals(next.id()))) {
                            current.add(0, next);
                            inboxCache.put(sessionId, List.copyOf(current));
                            saveInboxSnapshot(sessionId, current);
                        }
                    }
                    Thread.sleep(300);
                } else {
                    log.warn("队列消息执行失败 sessionId={}: {}", sessionId, error.getMessage());
                    Thread.sleep(200);
                }
            }
        }
    }

    private Set<String> inputModalitiesOf(String sessionId) {
        if (providerModels == null) {
            return null;
        }
        Session session = requireSession(sessionId);
        AgentConfig agent = resolveAgent(session);
        Long configId = sessionModelIdOf(session);
        if (configId == null && agent != null) {
            configId = agent.getModelId();
        }
        String modelName = sessionModelNameOf(session);
        if (modelName == null && modelConfigs != null && configId != null) {
            ModelConfig config = modelConfigs.findOrNull(configId);
            modelName = config == null ? null : config.getModel();
        }
        List<String> modalities = providerModels.cachedInputModalities(configId, modelName);
        return modalities == null ? null : Set.copyOf(modalities);
    }

    private static List<StreamEvent> mapChunk(ChatClientResponse response, StreamState state) {
        List<StreamEvent> events = new ArrayList<>();
        ChatResponse chat = response.chatResponse();
        if (chat == null) {
            return events;
        }
        recordFinishReason(chat, state);
        if (ToolCallDecisions.isAwaitingDecision(chat)) {
            state.paused.set(chat);
        }
        events.addAll(EventMapper.fromResponse(chat));
        return events;
    }

    private static void recordFinishReason(ChatResponse chat, StreamState state) {
        Generation result = chat.getResult();
        if (result == null) {
            return;
        }
        ChatGenerationMetadata metadata = result.getMetadata();
        String reason = metadata.getFinishReason();
        if (reason == null || reason.isBlank()) {
            return;
        }
        state.finishReason.set(reason);
    }

    private List<StreamEvent> tailEvents(String sessionId, StreamState state) {
        List<StreamEvent> tail = new ArrayList<>();
        if (state.paused.get() == null) {
            tail.add(EventMapper.done(state.finishReason.get()));
        } else {
            tail.add(approvalRequired(sessionId));
        }
        return tail;
    }

    private StreamEvent approvalRequired(String sessionId) {
        SessionEvent pending = turns.pendingQuestion(sessionId);
        if (pending == null) {
            throw new IllegalStateException("缺少待审批问题: " + sessionId);
        }
        ToolConfirmationQuestion question = ToolConfirmationQuestion.from(pending);
        List<Map<String, Object>> calls = question.toolCalls().stream()
            .map(SessionManager::approvalToolCall)
            .toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("question_id", pending.getId());
        payload.put("tool_calls", calls);
        return StreamEvent.of(EventMapper.APPROVAL_REQUIRED, payload);
    }

    private static Map<String, Object> approvalToolCall(
        ToolConfirmationQuestion.ToolCall call) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", call.key());
        item.put("name", call.name());
        item.put("arguments", call.arguments());
        item.put("awaiting_decision", call.awaitingDecision());
        return item;
    }

    private Session requireSession(String sessionId) {
        requireSessionId(sessionId);
        Session session = sessions.findById(sessionId);
        if (session == null) {
            throw new ServiceException(404, "SESSION_NOT_FOUND", "会话不存在: " + sessionId);
        }
        return session;
    }

    private static void requireSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "sessionId 不能为空");
        }
    }

    private ToolCallDecisions toDecisions(ToolConfirmationQuestion question,
                                                 List<ToolDecision> requested) {
        Map<String, ToolDecision> byKey = indexDecisions(requested);
        requireKnownCalls(byKey, question);
        List<ToolCallDecision> decisions = new ArrayList<>(question.toolCalls().size());
        for (ToolConfirmationQuestion.ToolCall call : question.toolCalls()) {
            decisions.add(toDecision(call, byKey));
        }
        return new ToolCallDecisions(decisions);
    }

    private static Map<String, ToolDecision> indexDecisions(List<ToolDecision> requested) {
        Map<String, ToolDecision> byKey = new LinkedHashMap<>();
        for (ToolDecision decision : requested) {
            addDecision(byKey, decision);
        }
        return byKey;
    }

    private static void addDecision(Map<String, ToolDecision> byKey, ToolDecision decision) {
        if (decision == null) {
            throw new ServiceException(400, "INVALID_DECISIONS", "工具决定不能为空");
        }
        if (byKey.put(decision.toolCallId(), decision) != null) {
            throw new ServiceException(400, "INVALID_DECISIONS",
                "重复的工具决定: " + decision.toolCallId());
        }
    }

    private static void requireKnownCalls(Map<String, ToolDecision> byKey,
                                          ToolConfirmationQuestion question) {
        Set<String> known = question.toolCalls().stream()
            .map(ToolConfirmationQuestion.ToolCall::key)
            .collect(Collectors.toSet());
        for (String key : byKey.keySet()) {
            if (!known.contains(key)) {
                throw new ServiceException(400, "INVALID_DECISIONS",
                    "未知的工具调用: " + key);
            }
        }
    }

    private ToolCallDecision toDecision(ToolConfirmationQuestion.ToolCall call,
                                        Map<String, ToolDecision> byKey) {
        if (!call.awaitingDecision()) {
            return chatClients.hasTool(call.name())
                ? ToolCallDecision.allow(call.key())
                : ToolCallDecision.deny(call.key(), "工具不存在或未挂载，已自动跳过");
        }
        ToolDecision decision = byKey.get(call.key());
        if (decision == null) {
            throw new ServiceException(400, "INVALID_DECISIONS",
                "缺少工具调用的决定: " + call.key());
        }
        if (decision.approved()) {
            return ToolCallDecision.allow(call.key());
        }
        return deniedDecision(call.key(), decision.message());
    }

    private static ToolCallDecision deniedDecision(String key, String message) {
        if (message == null || message.isBlank()) {
            return ToolCallDecision.deny(key);
        }
        return ToolCallDecision.deny(key, message);
    }

    static ServiceException toServiceException(Throwable error, String sessionId) {
        ServiceException serviceError = findCause(error, ServiceException.class);
        if (serviceError != null) {
            return serviceError;
        }
        return turnError(error, sessionId);
    }

    private static ServiceException turnError(Throwable error, String sessionId) {
        for (CauseMapping mapping : TURN_ERRORS) {
            if (findCause(error, mapping.type()) != null) {
                return new ServiceException(409, mapping.code(),
                    mapping.messagePrefix() + ": " + sessionId);
            }
        }
        return notParkedError(error, sessionId);
    }

    private static ServiceException notParkedError(Throwable error, String sessionId) {
        IllegalStateException stateError = findCause(error, IllegalStateException.class);
        if (stateError == null || !isNotParked(stateError)) {
            return null;
        }
        return new ServiceException(409, "NOT_WAITING_APPROVAL",
            "会话当前不在等待审批状态: " + sessionId);
    }

    private static boolean isNotParked(IllegalStateException error) {
        String message = error.getMessage();
        return message != null && message.contains("is not parked on a question");
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        Throwable current = error;
        while (current != null) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            Throwable next = current.getCause();
            if (next == current) {
                break;
            }
            current = next;
        }
        return null;
    }

    private ToolPermissionPolicy permissionPolicyOf(String sessionId) {
        if (permissionRules != null) {
            return permissionRules.policyForSession(requireSession(sessionId), List.of());
        }
        Map<String, Boolean> confirmations = toolSettings == null ? Map.of()
            : toolSettings.effectiveSessionConfirmations(sessionId);
        return ToolPermissionPolicy.fromConfirmations(confirmations);
    }

    private static void emitToolEvent(Sinks.Many<StreamEvent> sink, StreamEvent event) {
        sink.emitNext(event, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
    }

    private static final class StreamState {
        private final AtomicReference<ChatResponse> paused = new AtomicReference<>();
        private final AtomicReference<String> finishReason = new AtomicReference<>();
    }

    private record ActiveTurn(Flux<StreamEvent> events) {
    }

    private record TurnInvocation(String sessionId, String text,
                                  ToolCallDecisions resumeDecisions,
                                  List<String> fileIds, List<String> modelFileIds,
                                  boolean newTurn) {

        static TurnInvocation start(String sessionId, String text,
                                    List<String> fileIds, List<String> modelFileIds) {
            return new TurnInvocation(sessionId, text, null, fileIds, modelFileIds, true);
        }

        static TurnInvocation resume(String sessionId, ToolCallDecisions resumeDecisions) {
            return new TurnInvocation(sessionId, null, resumeDecisions, List.of(), List.of(), false);
        }
    }

    private record CauseMapping(Class<? extends Throwable> type, String code,
                                String messagePrefix) {
    }

    public record SessionUpdate(Set<String> provided, String title, Long agentId,
                                Long modelId, String modelName, String reasoningEffort,
                                Map<String, Boolean> toolConfirmations, Boolean archived) {

        public SessionUpdate {
            provided = provided == null ? Set.of() : Set.copyOf(provided);
        }

        static SessionUpdate titleOnly(String title) {
            return new SessionUpdate(Set.of("title"), title, null, null, null, null, null, null);
        }

        static SessionUpdate config(Long agentId, Long modelId, String modelName,
                                    Map<String, Boolean> toolConfirmations, String reasoningEffort) {
            return new SessionUpdate(CONFIG_UPDATE_FIELDS_SET, null, agentId, modelId, modelName,
                reasoningEffort, toolConfirmations, null);
        }

        boolean has(String field) {
            return provided.contains(field);
        }

        boolean hasAny(List<String> fields) {
            return fields.stream().anyMatch(provided::contains);
        }
    }

    public record ToolDecision(String toolCallId, boolean approved, String message) {

        public ToolDecision {
            if (toolCallId == null || toolCallId.isBlank()) {
                throw new IllegalArgumentException("toolCallId 不能为空");
            }
        }
    }

    public record ApprovalToolCall(String key, String name, String arguments, boolean awaitingDecision) {
    }

    public record PendingApproval(String questionId, List<ApprovalToolCall> toolCalls) {
    }

    public record SessionState(String status, String stopReason,
                               PendingApproval pendingApproval) {
    }

    public record SessionConfig(Long agentId, Long modelId, String modelName,
                                Map<String, Boolean> toolConfirmations,
                                String reasoningEffort) {
    }

    public record Usage(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    }

    public record HistoryItem(String id, Message message, String errorCode,
                              String errorMessage, Usage usage, Instant timestamp) {

        public boolean isError() {
            return message == null && usage == null;
        }

        public boolean isUsage() {
            return message == null && usage != null;
        }
    }

    public record Page(long total, List<Session> items) {
    }
}
