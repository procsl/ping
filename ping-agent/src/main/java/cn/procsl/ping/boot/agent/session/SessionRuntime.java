package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionCommand;
import cn.procsl.ping.boot.agent.session.value.SessionSnapshot;
import cn.procsl.ping.boot.agent.session.value.SessionSpecification;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NonNull;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnInProgressException;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springaicommunity.session.turn.advisor.TurnStoppedException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;
import reactor.core.publisher.Sinks;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiFunction;
import java.util.function.Consumer;

@Getter
public class SessionRuntime {

    private static final String SYSTEM_PROMPT = "你是 Ping AI 助手，请清晰、准确地回答用户的问题。";

    private static final String MATE_VERSION = "ping.version";
    private static final String MATE_TITLE = "ping.title";
    private static final String DEFAULT_TITLE = "新会话";
    private static final String MATE_REASONING_EFFORT = "ping.reasoning_effort";
    static final String MATE_WORKSPACE_ID = "ping.workspace_id";
    private static final String MATE_PARENT_SESSION_ID = "ping.parent_session_id";
    private static final String MATE_ARCHIVED = "ping.archived";
    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");
    private static final Map<String, BiFunction<Long, SessionEvent, SessionStreamEvent>> HISTORY_CONVERTERS = Map.of(
        "USER", (index, event) -> event.getMessage() instanceof UserMessage user
            ? SessionStreamEvent.User.of(event.getId(), user, index) : null,
        "ASSISTANT", (index, event) -> event.getMessage() instanceof AssistantMessage assistant
            ? SessionStreamEvent.Assistant.of(event.getId(), assistant, index) : null,
        "TOOL", (index, event) -> event.getMessage() instanceof ToolResponseMessage tool
            ? SessionStreamEvent.Tool.of(event.getId(), tool, index) : null,
        ERROR_EVENT_TYPE.name(), (index, event) -> SessionStreamEvent.Error.of(
            Objects.toString(event.getPayload().get("code"), "TURN_ERROR"),
            Objects.toString(event.getPayload().get("message"), ""), index)
    );

    private final String sessionId;
    private final ChatClient chatClient;
    @Getter(AccessLevel.NONE)
    private final SessionService sessionService;
    @Getter(AccessLevel.NONE)
    private final SessionRepositoryAdapter sessionRepository;
    @Getter(AccessLevel.NONE)
    private final SessionSpecification specification;
    @Getter(AccessLevel.NONE)
    private final OpenAiChatOptions modelOptions;
    @Getter(AccessLevel.NONE)
    private final Map<String, Object> metadata;
    @Getter(AccessLevel.NONE)
    private final TurnService turns;
    @Getter(AccessLevel.NONE)
    private final List<ToolCallback> tools;
    @Getter(AccessLevel.NONE)
    private final AtomicReference<Sinks.Empty<Void>> activeCancel = new AtomicReference<>();
    @Getter(AccessLevel.NONE)
    private final SessionChannel channel = new SessionChannel();
    @Getter(AccessLevel.NONE)
    private final Map<Class<? extends SessionCommand>, Consumer<?>> handlers = new HashMap<>();

    SessionRuntime(String sessionId, SessionService sessionService, SessionRepositoryAdapter sessionRepository,
                   ChatClient chatClient, SessionSpecification specification, List<ToolCallback> tools) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId 不能为空");
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient 不能为空");
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService 不能为空");
        this.sessionRepository = Objects.requireNonNull(sessionRepository, "sessionRepository 不能为空");
        this.tools = List.copyOf(Objects.requireNonNull(tools, "tools 不能为空"));
        this.specification = Objects.requireNonNull(specification, "specification 不能为空");
        this.modelOptions = specification.model();
        this.turns = new TurnService(sessionService);

        Map<String, Object> values = new LinkedHashMap<>();
        values.put(SessionAttributes.PRINCIPAL_NAME, "default");
        values.put(SessionAttributes.AGENT_NAME, "ping-ai");
        values.put(SessionAttributes.AGENT_VERSION, "1.0.0");
        values.put(MATE_VERSION, 1);
        values.put(MATE_WORKSPACE_ID, specification.workspace().id());
        values.put(MATE_TITLE, StringUtils.hasText(specification.title()) ? specification.title() : DEFAULT_TITLE);
        OpenAiChatOptions model = specification.model();
        this.ifNotNull(values, SessionAttributes.AGENT_MODEL, model.getModel());
        this.ifNotNull(values, MATE_REASONING_EFFORT, model.getReasoningEffort());
        this.ifNotNull(values, MATE_PARENT_SESSION_ID, specification.parentSessionId());
        this.metadata = Map.copyOf(values);
        this.register(SessionCommand.Message.class, this::submitMessage);
        this.register(SessionCommand.Approval.class, this::submitApproval);
        this.register(SessionCommand.Cancel.class, cancel -> this.cancelTurn(cancel.reason()));
    }

    public void submit(@NonNull SessionCommand command) {
        @SuppressWarnings("unchecked")
        Consumer<SessionCommand> handler = (Consumer<SessionCommand>) this.handlers.get(command.getClass());
        Optional.ofNullable(handler)
            .orElseThrow(() -> new IllegalArgumentException("暂不支持的命令类型: " + command.getClass().getSimpleName()))
            .accept(command);
    }

    private <T extends SessionCommand> void register(Class<T> type, Consumer<T> handler) {
        this.handlers.put(type, handler);
    }

    private void submitMessage(SessionCommand.Message message) {
        Sinks.Empty<Void> cancel = this.acquireCancel();
        this.channel.publish(SessionStreamEvent.Ack.of(message.commandId()));
        this.subscribeTurn(this.chatClient.prompt()
            .options(this.modelOptions.mutate())
            .system(SYSTEM_PROMPT)
            .toolCallbacks(this.tools)
            .user(message.text())
            .advisors(a -> {
                SessionAdvisors.session(this.sessionId).accept(a);
                a.param(SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY, this.metadata);
            })
            .stream().chatResponse(), cancel);
    }

    private void submitApproval(SessionCommand.Approval approval) {
        if (!this.turns.status(this.sessionId).isParked()) {
            throw new IllegalStateException("当前会话不在等待审批状态");
        }
        SessionEvent pending = this.turns.pendingQuestion(this.sessionId);
        if (pending == null || !Objects.equals(pending.getId(), approval.questionId())) {
            throw new IllegalArgumentException("questionId 与当前待处理审批不一致");
        }
        Sinks.Empty<Void> cancel = this.acquireCancel();
        ToolCallDecisions decisions = ToolCallDecisions.of(approval.decisions().stream()
            .map(SessionRuntime::toToolDecision)
            .toArray(ToolCallDecision[]::new));
        this.channel.publish(SessionStreamEvent.Ack.of(approval.commandId()));
        this.subscribeTurn(this.chatClient.prompt()
            .options(this.modelOptions.mutate())
            .toolCallbacks(this.tools)
            .advisors(a -> {
                TurnStatusAdvisor.decisions(this.sessionId, decisions).accept(a);
                a.param(SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY, this.metadata);
            })
            .stream().chatResponse(), cancel);
    }

    private static ToolCallDecision toToolDecision(SessionCommand.Approval.ToolDecision decision) {
        return decision.approved()
            ? ToolCallDecision.allow(decision.toolCallId())
            : ToolCallDecision.deny(decision.toolCallId(),
                StringUtils.hasText(decision.message()) ? decision.message() : ToolCallDecision.DEFAULT_DENY_MESSAGE);
    }

    private Sinks.Empty<Void> acquireCancel() {
        Sinks.Empty<Void> cancel = Sinks.empty();
        do {
            if (this.activeCancel.get() != null) {
                throw new IllegalStateException("当前会话已有正在运行的任务");
            }
        } while (!this.activeCancel.compareAndSet(null, cancel));
        return cancel;
    }

    private void subscribeTurn(Flux<ChatResponse> responses, Sinks.Empty<Void> cancel) {
        responses.map(response -> response.getResult() != null ? response.getResult().getOutput() : null)
            .filter(Objects::nonNull)
            .map(SessionStreamEvent.Delta::of)
            .takeUntilOther(cancel.asMono())
            .doOnComplete(this::publishApprovalIfParked)
            .doFinally(signal -> {
                this.activeCancel.compareAndSet(cancel, null);
                this.channel.publish(this.turnEnd(signal));
            })
            .subscribe(this.channel::publish, this::publishStreamError);
    }

    private SessionStreamEvent.TurnEnd turnEnd(SignalType signal) {
        if (signal == SignalType.ON_ERROR) {
            return SessionStreamEvent.TurnEnd.failed();
        }
        return this.turns.status(this.sessionId).isParked()
            ? SessionStreamEvent.TurnEnd.waitingApproval()
            : SessionStreamEvent.TurnEnd.completed();
    }

    private void publishApprovalIfParked() {
        if (!this.turns.status(this.sessionId).isParked()) {
            return;
        }
        SessionEvent pending = this.turns.pendingQuestion(this.sessionId);
        if (pending == null) {
            return;
        }
        ToolConfirmationQuestion question = ToolConfirmationQuestion.from(pending);
        List<SessionStreamEvent.Approval.Call> calls = question.toolCalls().stream()
            .map(call -> new SessionStreamEvent.Approval.Call(call.key(), call.name(), call.arguments()))
            .toList();
        this.channel.publish(SessionStreamEvent.Approval.of(pending.getId(), calls));
    }

    public Flux<SessionStreamEvent> stream() {
        return this.channel.stream();
    }

    public HistoryPage history(int offset, int limit) {
        if (offset < 1) {
            throw new IllegalArgumentException("offset 必须从 1 开始");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        List<SessionStreamEvent> events = this.sessionRepository.findRows(this.sessionId).stream()
            .map(this::toStreamEvent)
            .filter(Objects::nonNull)
            .toList();
        long start = offset - 1L;
        int fromIndex = (int) Math.min(start, events.size());
        int toIndex = (int) Math.min(start + limit, events.size());
        return new HistoryPage(events.subList(fromIndex, toIndex), events.size(), toIndex < events.size());
    }

    public SessionSnapshot snapshot() {
        Session session = this.sessionService.findById(this.sessionId);
        boolean archived = session != null
            && Boolean.parseBoolean(String.valueOf(session.metadata().getOrDefault(MATE_ARCHIVED, false)));
        SessionSnapshot.Status status = this.toSnapshotStatus(this.turns.status(this.sessionId));
        return new SessionSnapshot(this.sessionId, this.specification, archived,
            session != null ? session.createdAt() : null,
            session != null ? session.expiresAt() : null, status);
    }

    private SessionSnapshot.Status toSnapshotStatus(TurnStatus turnStatus) {
        if (turnStatus.isParked()) {
            return SessionSnapshot.Status.WAITING_APPROVAL;
        }
        return turnStatus.isRunning() ? SessionSnapshot.Status.RUNNING : SessionSnapshot.Status.IDLE;
    }

    private SessionStreamEvent toStreamEvent(HistoryEvent row) {
        String key = row.getMessageType() != null ? row.getMessageType() : row.getEventType();
        BiFunction<Long, SessionEvent, SessionStreamEvent> converter = HISTORY_CONVERTERS.get(key);
        return converter != null ? converter.apply(row.getSeq(), this.sessionRepository.toEvent(row)) : null;
    }

    private void ifNotNull(Map<String, Object> values, String key, Object value) {
        if (value != null) {
            values.put(key, value);
        }
    }

    private void cancelTurn(String reason) {
        TurnStatus status = this.turns.status(this.sessionId);
        if (status.isRunning()) {
            this.turns.stop(this.sessionId, StringUtils.hasText(reason) ? reason : "用户取消");
        }
        Sinks.Empty<Void> cancel = this.activeCancel.get();
        if (cancel != null) {
            cancel.tryEmitEmpty();
        }
    }

    private void publishStreamError(Throwable error) {
        if (error instanceof TurnStoppedException) {
            return;
        }
        String code = error instanceof TurnInProgressException ? "SESSION_BUSY" : "LLM_ERROR";
        this.channel.publish(SessionStreamEvent.Error.of(code, error.getMessage()));
    }

    public record HistoryPage(List<SessionStreamEvent> items, long total, boolean hasMore) {
        public HistoryPage {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }
}
