package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.media.MediaHydrationAdvisor;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.model.ProviderModelService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.runtime.ModelRef;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.session.SessionManager.ApprovalToolCall;
import cn.procsl.ping.boot.ai.session.SessionManager.PendingApproval;
import cn.procsl.ping.boot.ai.session.SessionManager.SessionState;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.workspace.Workspace;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.PartialReplyAdvisor;
import cn.procsl.ping.boot.ai.stream.SteerInjectionAdvisor;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnInProgressException;
import org.springaicommunity.session.turn.TurnNoLongerRunsException;
import org.springaicommunity.session.turn.TurnParkedException;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springaicommunity.session.turn.advisor.TurnStoppedException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

class TurnRunner {

    private static final Logger log = LoggerFactory.getLogger(TurnRunner.class);
    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");
    private static final EventType USAGE_EVENT_TYPE = EventType.of("PING.AI.USAGE");
    private static final int MAX_MODEL_FILES_PER_MESSAGE = 40;
    private static final long MAX_DRAIN_MILLIS = 6 * 60 * 60 * 1000L;
    private static final List<CauseMapping> TURN_ERRORS = List.of(
        new CauseMapping(TurnInProgressException.class, "AGENT_BUSY", "会话正在运行中"),
        new CauseMapping(TurnParkedException.class, "APPROVAL_PENDING", "当前会话正在等待审批"),
        new CauseMapping(TurnNoLongerRunsException.class, "TURN_ENDED", "会话回合已结束"),
        new CauseMapping(TurnStoppedException.class, "TURN_STOPPED", "会话回合已停止")
    );

    private final SessionStore store;
    private final SessionSettings settings;
    private final SessionInbox inbox;
    private final SessionService sessions;
    private final TurnService turns;
    private final ChatClientFactory chatClients;
    private final MediaFileService mediaFiles;
    private final ModelConfigService modelConfigs;
    private final ProviderModelService providerModels;
    private final Workspaces workspaces;
    private final ToolRegistry toolRegistry;
    private final Map<String, Sinks.Empty<Void>> cancellations = new ConcurrentHashMap<>();
    private final Set<String> draining = ConcurrentHashMap.newKeySet();

    TurnRunner(SessionStore store, SessionSettings settings, SessionInbox inbox,
               SessionService sessions, TurnService turns, ChatClientFactory chatClients,
               MediaFileService mediaFiles, ModelConfigService modelConfigs,
               ProviderModelService providerModels, Workspaces workspaces,
               ToolRegistry toolRegistry) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.settings = Objects.requireNonNull(settings, "settings 不能为空");
        this.inbox = Objects.requireNonNull(inbox, "inbox 不能为空");
        this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
        this.turns = Objects.requireNonNull(turns, "turns 不能为空");
        this.chatClients = Objects.requireNonNull(chatClients, "chatClients 不能为空");
        this.mediaFiles = Objects.requireNonNull(mediaFiles, "mediaFiles 不能为空");
        this.modelConfigs = Objects.requireNonNull(modelConfigs, "modelConfigs 不能为空");
        this.providerModels = Objects.requireNonNull(providerModels, "providerModels 不能为空");
        this.workspaces = Objects.requireNonNull(workspaces, "workspaces 不能为空");
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry 不能为空");
    }

    Flux<StreamEvent> chat(String sessionId, String text, List<String> fileIds,
                           List<String> modelFileIds, List<PermissionRule> extraRules) {
        store.require(sessionId);
        List<String> attachments = safeList(mediaFiles.validateForModel(fileIds));
        List<String> modelAttachments = safeList(
            mediaFiles.validateForModel(modelFileIds, MAX_MODEL_FILES_PER_MESSAGE));
        if (!StringUtils.hasText(text) && attachments.isEmpty() && modelAttachments.isEmpty()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "text 和 file_ids 不能同时为空");
        }
        if (turns.status(sessionId).isRunning()) {
            throw new ServiceException(409, "AGENT_BUSY", "会话正在运行中: " + sessionId);
        }
        inbox.resume(sessionId);
        return execute(TurnInvocation.start(sessionId, text, attachments, modelAttachments, extraRules));
    }

    Flux<StreamEvent> decide(String sessionId, String questionId, List<ToolDecision> decisions,
                             List<PermissionRule> extraRules) {
        store.require(sessionId);
        if (questionId == null || questionId.isBlank()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "questionId 不能为空");
        }
        if (decisions == null) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "decisions 不能为空");
        }
        SessionEvent pending = requirePendingApproval(sessionId);
        if (!pending.getId().equals(questionId)) {
            throw new ServiceException(409, "APPROVAL_EXPIRED", "审批问题已失效: " + questionId);
        }
        ToolConfirmationQuestion question = ToolConfirmationQuestion.from(pending);
        ToolCallDecisions decisionSet = toDecisions(question, decisions);
        return execute(TurnInvocation.resume(sessionId, decisionSet, extraRules));
    }

    SessionState stateOf(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        PendingApproval pending = status.isParked() ? pendingApproval(sessionId) : null;
        StopReason stopReason = status.stopReason();
        return new SessionState(status.status().name(),
            stopReason == null ? null : stopReason.name(), pending);
    }

    boolean isBusy(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        return status != null && (status.isRunning() || status.isParked());
    }

    void cancel(String sessionId) {
        store.require(sessionId);
        TurnStatus status = turns.status(sessionId);
        if (status.isParked()) {
            throw new ServiceException(409, "APPROVAL_PENDING",
                "当前会话正在等待审批，请提交拒绝决定或发送新消息");
        }
        inbox.pauseAndPromote(sessionId);
        if (status.isRunning()) {
            turns.stop(sessionId, "用户取消");
        }
        Sinks.Empty<Void> cancellation = cancellations.get(sessionId);
        if (cancellation != null) {
            cancellation.tryEmitEmpty();
        }
    }

    void scheduleDrain(String sessionId) {
        if (inbox.isPaused(sessionId) || !draining.add(sessionId)) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                runDrainLoop(sessionId);
            } catch (RuntimeException error) {
                log.debug("队列派发结束 sessionId={}: {}", sessionId, error.getMessage());
            } finally {
                draining.remove(sessionId);
                try {
                    if (!inbox.isPaused(sessionId)
                            && (inbox.hasDispatchable(sessionId) || !isBusy(sessionId)
                                && inbox.list(sessionId).stream().anyMatch(item ->
                                    SessionInbox.DELIVERY_STEER.equals(item.delivery())))) {
                        scheduleDrain(sessionId);
                    }
                } catch (RuntimeException error) {
                    log.debug("检查会话收件箱续跑跳过 sessionId={}: {}", sessionId, error.getMessage());
                }
            }
        });
    }

    private void runDrainLoop(String sessionId) {
        long deadline = System.currentTimeMillis() + MAX_DRAIN_MILLIS;
        while (System.currentTimeMillis() < deadline && !inbox.isPaused(sessionId)) {
            if (isBusy(sessionId)) {
                sleep(200);
                continue;
            }
            SessionInbox.Item next = inbox.claimNext(sessionId);
            if (next == null) {
                return;
            }
            try {
                chatQueued(sessionId, next.text(), next.fileIds(), next.modelFileIds())
                    .then().block(Duration.ofMinutes(30));
                inbox.complete(sessionId, next.id());
            } catch (RuntimeException error) {
                boolean retryable = inbox.fail(sessionId, next, error);
                if (!retryable) {
                    log.warn("队列消息执行失败，已保留为 failed 状态 sessionId={}: {}",
                        sessionId, error.getMessage());
                }
                sleep(retryable ? 300 : 200);
            }
        }
    }

    private Flux<StreamEvent> chatQueued(String sessionId, String text, List<String> fileIds,
                                         List<String> modelFileIds) {
        return execute(TurnInvocation.start(sessionId, text,
            safeList(fileIds), safeList(modelFileIds), List.of()));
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

    private Flux<StreamEvent> execute(TurnInvocation invocation) {
        String sessionId = invocation.sessionId();
        Flux<StreamEvent> source = Flux.defer(() -> {
            Sinks.Empty<Void> cancellation = registerCancellation(sessionId);
            return Flux.defer(() -> stream(invocation))
                .onErrorResume(error -> mapError(error, sessionId))
                .takeUntilOther(cancellation.asMono())
                .doFinally(signal -> {
                    cancellations.remove(sessionId, cancellation);
                    scheduleDrain(sessionId);
                });
        });
        return source.publish().autoConnect(1);
    }

    private Sinks.Empty<Void> registerCancellation(String sessionId) {
        Sinks.Empty<Void> cancellation = Sinks.empty();
        if (cancellations.putIfAbsent(sessionId, cancellation) != null) {
            throw new ServiceException(409, "AGENT_BUSY", "会话正在运行中: " + sessionId);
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
                .sessionId(sessionId).type(USAGE_EVENT_TYPE).payload(event.payload()).build());
        } catch (RuntimeException error) {
            log.warn("保存会话 usage 事件失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    private void recordError(String sessionId, String code, String message) {
        try {
            sessions.appendEvent(SessionEvent.builder()
                .sessionId(sessionId).type(ERROR_EVENT_TYPE)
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
        RuntimeSnapshot snapshot = settings.snapshot(sessionId);
        ToolPermissionPolicy policy = settings.permissionPolicy(snapshot, invocation.extraRules());
        ModelRef modelRef = snapshot.modelRef();
        Workspace workspace = workspaces.open(settings.workspaceId(sessionId));
        ToolRegistry.ToolSet tools = toolSetFor(workspace);
        ChatClient chatClient = chatClients.create(settings.resolveAgent(snapshot),
            modelRef == null ? null : modelRef.configId(),
            modelRef == null ? null : modelRef.modelName(),
            snapshot.reasoningEffort(), policy, tools.callbacks(), toolEvents);
        ChatClient.ChatClientRequestSpec spec = chatClient.prompt();
        if (invocation.newTurn()) {
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (invocation.fileIds() != null && !invocation.fileIds().isEmpty()) {
                metadata.put(MediaFileService.FILE_IDS_METADATA, invocation.fileIds());
            }
            if (invocation.modelFileIds() != null && !invocation.modelFileIds().isEmpty()
                    && !invocation.modelFileIds().equals(invocation.fileIds())) {
                metadata.put(MediaFileService.MODEL_FILE_IDS_METADATA,
                    List.copyOf(invocation.modelFileIds()));
            }
            UserMessage userMessage = UserMessage.builder()
                .text(invocation.text() == null ? "" : invocation.text())
                .metadata(metadata).build();
            spec.messages(List.of(userMessage));
            spec.advisors(SessionAdvisors.session(sessionId));
        } else {
            spec.advisors(TurnStatusAdvisor.decisions(sessionId, invocation.resumeDecisions()));
        }
        spec.advisors(advisors -> {
            advisors.advisors(new PartialReplyAdvisor(sessions, sessionId));
            advisors.advisors(new SteerInjectionAdvisor(
                () -> inbox.admitSteers(sessionId, toolEvents).stream()
                    .map(message -> (org.springframework.ai.chat.messages.Message) message).toList()));
            advisors.advisors(new MediaHydrationAdvisor(mediaFiles, inputModalitiesOf(snapshot)));
        });
        return spec;
    }

    private ToolRegistry.ToolSet toolSetFor(Workspace workspace) {
        return new ToolRegistry.ToolSet(chatClients.toolCallbacks(toolRegistry.builtIn(workspace)));
    }

    private boolean hasTool(String name) {
        if (ToolRegistry.BUILTIN_NAMES.contains(name)) return true;
        return chatClients.externalCallbacks().stream()
            .anyMatch(cb -> cb.getToolDefinition() != null && name.equals(cb.getToolDefinition().name()));
    }

    private Set<String> inputModalitiesOf(RuntimeSnapshot snapshot) {
        AgentConfig agent = settings.resolveAgent(snapshot);
        ModelRef modelRef = snapshot.modelRef();
        Long configId = modelRef == null ? null : modelRef.configId();
        if (configId == null && agent != null) {
            configId = agent.getModelId();
        }
        String modelName = modelRef == null ? null : modelRef.modelName();
        if (modelName == null && configId != null) {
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
        Generation result = chat.getResult();
        if (result != null) {
            ChatGenerationMetadata metadata = result.getMetadata();
            String reason = metadata.getFinishReason();
            if (reason != null && !reason.isBlank()) {
                state.finishReason.set(reason);
            }
        }
        if (ToolCallDecisions.isAwaitingDecision(chat)) {
            state.paused.set(chat);
        }
        events.addAll(EventMapper.fromResponse(chat));
        return events;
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
            .map(TurnRunner::approvalToolCall).toList();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("question_id", pending.getId());
        payload.put("tool_calls", calls);
        return StreamEvent.of(EventMapper.APPROVAL_REQUIRED, payload);
    }

    private static Map<String, Object> approvalToolCall(ToolConfirmationQuestion.ToolCall call) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("key", call.key());
        item.put("name", call.name());
        item.put("arguments", call.arguments());
        item.put("awaiting_decision", call.awaitingDecision());
        return item;
    }

    private ToolCallDecisions toDecisions(ToolConfirmationQuestion question,
                                          List<ToolDecision> requested) {
        Map<String, ToolDecision> byKey = new LinkedHashMap<>();
        for (ToolDecision decision : requested) {
            if (decision == null) {
                throw new ServiceException(400, "INVALID_DECISIONS", "工具决定不能为空");
            }
            if (byKey.put(decision.toolCallId(), decision) != null) {
                throw new ServiceException(400, "INVALID_DECISIONS",
                    "重复的工具决定: " + decision.toolCallId());
            }
        }
        Set<String> known = question.toolCalls().stream()
            .map(ToolConfirmationQuestion.ToolCall::key).collect(Collectors.toSet());
        for (String key : byKey.keySet()) {
            if (!known.contains(key)) {
                throw new ServiceException(400, "INVALID_DECISIONS", "未知的工具调用: " + key);
            }
        }
        List<ToolCallDecision> decisions = new ArrayList<>(question.toolCalls().size());
        for (ToolConfirmationQuestion.ToolCall call : question.toolCalls()) {
            if (!call.awaitingDecision()) {
                decisions.add(hasTool(call.name())
                    ? ToolCallDecision.allow(call.key())
                    : ToolCallDecision.deny(call.key(), "工具不存在或未挂载，已自动跳过"));
                continue;
            }
            ToolDecision decision = byKey.get(call.key());
            if (decision == null) {
                throw new ServiceException(400, "INVALID_DECISIONS",
                    "缺少工具调用的决定: " + call.key());
            }
            if (decision.approved()) {
                decisions.add(ToolCallDecision.allow(call.key()));
            } else if (decision.message() == null || decision.message().isBlank()) {
                decisions.add(ToolCallDecision.deny(call.key()));
            } else {
                decisions.add(ToolCallDecision.deny(call.key(), decision.message()));
            }
        }
        return new ToolCallDecisions(decisions);
    }

    static ServiceException toServiceException(Throwable error, String sessionId) {
        ServiceException serviceError = findCause(error, ServiceException.class);
        if (serviceError != null) {
            return serviceError;
        }
        for (CauseMapping mapping : TURN_ERRORS) {
            if (findCause(error, mapping.type()) != null) {
                return new ServiceException(409, mapping.code(),
                    mapping.messagePrefix() + ": " + sessionId);
            }
        }
        IllegalStateException stateError = findCause(error, IllegalStateException.class);
        if (stateError != null && stateError.getMessage() != null
                && stateError.getMessage().contains("is not parked on a question")) {
            return new ServiceException(409, "NOT_WAITING_APPROVAL",
                "会话当前不在等待审批状态: " + sessionId);
        }
        return null;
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

    private static void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
        }
    }

    private static List<String> safeList(List<String> value) {
        return value == null ? List.of() : value;
    }

    private static final class StreamState {
        private final AtomicReference<ChatResponse> paused = new AtomicReference<>();
        private final AtomicReference<String> finishReason = new AtomicReference<>();
    }

    private record TurnInvocation(String sessionId, String text,
                                  ToolCallDecisions resumeDecisions,
                                  List<String> fileIds, List<String> modelFileIds,
                                  boolean newTurn, List<PermissionRule> extraRules) {

        TurnInvocation {
            extraRules = extraRules == null ? List.of() : List.copyOf(extraRules);
        }

        static TurnInvocation start(String sessionId, String text,
                                    List<String> fileIds, List<String> modelFileIds,
                                    List<PermissionRule> extraRules) {
            return new TurnInvocation(sessionId, text, null, fileIds, modelFileIds, true, extraRules);
        }

        static TurnInvocation resume(String sessionId, ToolCallDecisions resumeDecisions,
                                     List<PermissionRule> extraRules) {
            return new TurnInvocation(sessionId, null, resumeDecisions, List.of(), List.of(), false, extraRules);
        }
    }

    private record CauseMapping(Class<? extends Throwable> type, String code,
                                String messagePrefix) {
    }
}
