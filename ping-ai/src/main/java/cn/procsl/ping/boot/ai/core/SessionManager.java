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
import java.time.Instant;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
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
    private static final String TITLE_METADATA = "title";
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
    private final Map<String, Sinks.Empty<Void>> cancellations = new ConcurrentHashMap<>();
    private final Map<String, ActiveTurn> activeTurns = new ConcurrentHashMap<>();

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
        String sessionTitle = title == null || title.isBlank() ? "新会话" : title.trim();
        AgentConfig agent = resolveCreateAgent(agentId);
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(AGENT_METADATA, AGENT_METADATA_VALUE);
        metadata.put(TITLE_METADATA, sessionTitle);
        if (agent != null) {
            metadata.put(AGENT_ID_METADATA, String.valueOf(agent.getId()));
        }
        if (toolConfirmations != null && toolSettings != null) {
            Map<String, Boolean> normalized =
                toolSettings.normalizeSessionConfirmations(toolConfirmations);
            if (!normalized.isEmpty()) {
                metadata.put(ToolSettingService.TOOL_CONFIRMATIONS_METADATA, normalized);
            }
        }
        return sessions.create(CreateSessionRequest.builder()
            .metadata(metadata)
            .build());
    }

    private AgentConfig resolveCreateAgent(Long agentId) {
        if (agentConfigs == null) {
            return null;
        }
        if (agentId == null) {
            return agentConfigs.findDefault();
        }
        AgentConfig agent = agentConfigs.findOrNull(agentId);
        if (agent == null) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + agentId);
        }
        return agent;
    }

    public Long sessionAgentId(String sessionId) {
        return agentId(requireSession(sessionId));
    }

    private static Long agentId(Session session) {
        if (session.metadata() == null) {
            return null;
        }
        Object value = session.metadata().get(AGENT_ID_METADATA);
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

    private AgentConfig resolveAgent(Session session) {
        if (agentConfigs == null || session == null) {
            return null;
        }
        Long agentId = agentId(session);
        AgentConfig agent = agentId == null ? null : agentConfigs.findOrNull(agentId);
        return agent != null ? agent : agentConfigs.findDefault();
    }

    public SessionConfig sessionConfig(String sessionId) {
        Session session = requireSession(sessionId);
        Map<String, Boolean> confirmations = toolSettings == null ? Map.of()
            : toolSettings.effectiveSessionConfirmations(session.metadata());
        return new SessionConfig(agentId(session), modelIdOf(session), modelNameOf(session),
            confirmations, reasoningEffortOf(session));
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
        Session session = requireSession(sessionId);
        requireSessionIdle(sessionId);
        if (agentId != null && (agentConfigs == null || agentConfigs.findOrNull(agentId) == null)) {
            throw new ServiceException(404, "AGENT_NOT_FOUND", "Agent 配置不存在: " + agentId);
        }
        if (modelId != null && !chatClients.hasModel(modelId)) {
            throw new ServiceException(404, "MODEL_NOT_FOUND", "模型配置不存在: " + modelId);
        }
        String normalizedModelName = normalizeModelName(modelId, modelName);
        String effort = normalizeReasoningEffort(reasoningEffort);
        Map<String, Object> metadata = session.metadata() == null
            ? new LinkedHashMap<>() : new LinkedHashMap<>(session.metadata());
        if (agentId == null) {
            metadata.remove(AGENT_ID_METADATA);
        } else {
            metadata.put(AGENT_ID_METADATA, String.valueOf(agentId));
        }
        if (modelId == null) {
            metadata.remove(MODEL_ID_METADATA);
        } else {
            metadata.put(MODEL_ID_METADATA, String.valueOf(modelId));
        }
        if (normalizedModelName == null) {
            metadata.remove(MODEL_NAME_METADATA);
        } else {
            metadata.put(MODEL_NAME_METADATA, normalizedModelName);
        }
        if (effort == null) {
            metadata.remove(REASONING_EFFORT_METADATA);
        } else {
            metadata.put(REASONING_EFFORT_METADATA, effort);
        }
        if (toolConfirmations != null && toolSettings != null) {
            Map<String, Boolean> normalized =
                toolSettings.normalizeSessionConfirmations(toolConfirmations);
            if (normalized.isEmpty()) {
                metadata.remove(ToolSettingService.TOOL_CONFIRMATIONS_METADATA);
            } else {
                metadata.put(ToolSettingService.TOOL_CONFIRMATIONS_METADATA, normalized);
            }
        }
        if (sessionRepository == null) {
            throw new IllegalStateException("sessionRepository 不能为空");
        }
        Session updated = Session.builder()
            .id(session.id())
            .createdAt(session.createdAt())
            .expiresAt(session.expiresAt())
            .metadata(metadata)
            .build();
        sessionRepository.save(updated);
        return sessionConfig(sessionId);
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
        if (session.metadata() == null) {
            return null;
        }
        Object value = session.metadata().get(MODEL_ID_METADATA);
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
        List<Session> all = sessions.findByMetadata(AGENT_METADATA, AGENT_METADATA_VALUE).stream()
            .sorted(Comparator.comparing(Session::createdAt).reversed())
            .toList();
        int start = Math.min(Math.max(offset, 0), all.size());
        int end = Math.min(start + Math.max(limit, 1), all.size());
        return new Page(all.size(), all.subList(start, end));
    }

    public Session findSession(String sessionId) {
        return requireSession(sessionId);
    }

    public void deleteSession(String sessionId) {
        SessionState state = state(sessionId);
        if ("RUNNING".equals(state.status()) || state.pendingApproval() != null) {
            throw new ServiceException(409, "SESSION_BUSY",
                "会话正在运行或等待审批，无法删除: " + sessionId);
        }
        sessions.delete(sessionId);
    }

    public List<Message> findMessages(String sessionId) {
        requireSession(sessionId);
        return sessions.getActiveMessages(sessionId);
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

    public Session branch(String sessionId, int userMessageIndex) {
        Session source = requireSession(sessionId);
        requireSessionIdle(sessionId);
        List<SessionEvent> prefix = prefixEvents(sessionId, userMessageIndex, true);
        AgentConfig sourceAgent = resolveAgent(source);
        Map<String, Boolean> sourceConfirmations = toolSettings == null ? null
            : toolSettings.sessionOverrides(source.metadata());
        Session branch = createSession(branchTitle(source),
            sourceAgent == null ? null : sourceAgent.getId(), sourceConfirmations);
        copyEvents(branch.id(), prefix);
        return branch;
    }

    public void rewind(String sessionId, int userMessageIndex) {
        Session source = requireSession(sessionId);
        requireSessionIdle(sessionId);
        List<SessionEvent> prefix = prefixEvents(sessionId, userMessageIndex, false);
        Map<String, Object> metadata = source.metadata() == null
            ? new LinkedHashMap<>(Map.of(
                AGENT_METADATA, AGENT_METADATA_VALUE,
                TITLE_METADATA, "新会话"))
            : new LinkedHashMap<>(source.metadata());
        sessions.delete(sessionId);
        sessions.create(CreateSessionRequest.builder()
            .id(sessionId)
            .metadata(metadata)
            .build());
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
        return (title == null || title.isBlank() ? "新会话" : title) + " · 分支";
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
        return execute(sessionId, text, null, List.of(), true, attachments, modelAttachments);
    }

    private static final int MAX_MODEL_FILES_PER_MESSAGE = 40;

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
        List<AssistantMessage.ToolCall> pendingCalls = pendingCalls(sessionId);
        return execute(sessionId, null, decisionSet, pendingCalls, false, List.of(), List.of());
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

    private Flux<StreamEvent> execute(String sessionId, String text,
                                      ToolCallDecisions resumeDecisions,
                                      List<AssistantMessage.ToolCall> pendingCalls, boolean newTurn,
                                      List<String> fileIds, List<String> modelFileIds) {
        Sinks.Empty<Void> cancellation = registerCancellation(sessionId);
        AtomicReference<ActiveTurn> activeRef = new AtomicReference<>();
        Flux<StreamEvent> events = Flux.defer(() ->
                stream(sessionId, text, resumeDecisions, pendingCalls, newTurn, fileIds, modelFileIds))
            .onErrorResume(error -> mapError(error, sessionId))
            .takeUntilOther(cancellation.asMono())
            .doFinally(signal -> {
                cancellations.remove(sessionId, cancellation);
                ActiveTurn active = activeRef.get();
                if (active != null) {
                    activeTurns.remove(sessionId, active);
                }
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

    private Flux<StreamEvent> stream(String sessionId, String text,
                                     ToolCallDecisions resumeDecisions,
                                     List<AssistantMessage.ToolCall> pendingCalls,
                                     boolean newTurn, List<String> fileIds, List<String> modelFileIds) {
        Queue<StreamEvent> toolEvents = new ConcurrentLinkedQueue<>();
        StreamState state = new StreamState();
        ChatClient.ChatClientRequestSpec spec = buildRequest(
            sessionId, text, resumeDecisions, pendingCalls, newTurn, toolEvents, fileIds, modelFileIds);
        return spec.stream().chatClientResponse()
            .concatMapIterable(response -> mapChunk(response, toolEvents, state))
            .doOnNext(event -> recordUsage(sessionId, event))
            .concatWith(Flux.defer(() ->
                Flux.fromIterable(tailEvents(sessionId, toolEvents, state))));
    }

    private ChatClient.ChatClientRequestSpec buildRequest(
        String sessionId, String text, ToolCallDecisions resumeDecisions,
        List<AssistantMessage.ToolCall> pendingCalls, boolean newTurn,
        Queue<StreamEvent> toolEvents, List<String> fileIds, List<String> modelFileIds) {
        ChatClient chatClient;
        if (sessionRepository == null) {
            chatClient = chatClients.create(null, Map.of(), toolEvents);
        } else {
            Session session = requireSession(sessionId);
            Map<String, Boolean> confirmations = toolSettings == null ? Map.of()
                : toolSettings.effectiveSessionConfirmations(session.metadata());
            chatClient = chatClients.create(resolveAgent(session), modelIdOf(session),
                modelNameOf(session), reasoningEffortOf(session), confirmations, toolEvents);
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
        ToolResultEventAdvisor toolResultAdvisor = pendingCalls.isEmpty()
            ? null : new ToolResultEventAdvisor(pendingCalls, toolEvents);
        spec.advisors(advisors -> {
            advisors.advisors(partialReply);
            if (mediaFiles != null) {
                advisors.advisors(new MediaHydrationAdvisor(mediaFiles, inputModalitiesOf(sessionId)));
            }
            if (toolResultAdvisor != null) {
                advisors.advisors(toolResultAdvisor);
            }
        });
        return spec;
    }

    private Set<String> inputModalitiesOf(String sessionId) {
        if (providerModels == null) {
            return null;
        }
        Session session = requireSession(sessionId);
        AgentConfig agent = resolveAgent(session);
        Long configId = modelIdOf(session);
        if (configId == null && agent != null) {
            configId = agent.getModelId();
        }
        String modelName = modelNameOf(session);
        if (modelName == null && modelConfigs != null && configId != null) {
            ModelConfig config = modelConfigs.findOrNull(configId);
            modelName = config == null ? null : config.getModel();
        }
        List<String> modalities = providerModels.cachedInputModalities(configId, modelName);
        return modalities == null ? null : Set.copyOf(modalities);
    }

    private static List<StreamEvent> mapChunk(ChatClientResponse response,
                                              Queue<StreamEvent> toolEvents,
                                              StreamState state) {
        List<StreamEvent> events = new ArrayList<>();
        drain(toolEvents, events);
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

    private List<StreamEvent> tailEvents(String sessionId, Queue<StreamEvent> toolEvents,
                                         StreamState state) {
        List<StreamEvent> tail = new ArrayList<>();
        drain(toolEvents, tail);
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

    private List<AssistantMessage.ToolCall> pendingCalls(String sessionId) {
        List<Message> messages = sessions.getActiveMessages(sessionId);
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (messages.get(index) instanceof AssistantMessage assistant
                && assistant.hasToolCalls()) {
                return assistant.getToolCalls();
            }
        }
        throw new ServiceException(409, "APPROVAL_EXPIRED", "缺少待审批的工具调用: " + sessionId);
    }

    private static ToolCallDecisions toDecisions(ToolConfirmationQuestion question,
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

    private static ToolCallDecision toDecision(ToolConfirmationQuestion.ToolCall call,
                                               Map<String, ToolDecision> byKey) {
        if (!call.awaitingDecision()) {
            return ToolCallDecision.allow(call.key());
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

    private static void drain(Queue<StreamEvent> source, List<StreamEvent> target) {
        StreamEvent event;
        while ((event = source.poll()) != null) {
            target.add(event);
        }
    }

    private static final class StreamState {
        private final AtomicReference<ChatResponse> paused = new AtomicReference<>();
        private final AtomicReference<String> finishReason = new AtomicReference<>();
    }

    private record ActiveTurn(Flux<StreamEvent> events) {
    }

    private record CauseMapping(Class<? extends Throwable> type, String code,
                                String messagePrefix) {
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
