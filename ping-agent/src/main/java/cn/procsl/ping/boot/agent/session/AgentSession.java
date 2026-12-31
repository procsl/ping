package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionHistoryPage;
import cn.procsl.ping.boot.agent.session.value.SessionSnapshot;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springaicommunity.session.turn.TurnInProgressException;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springaicommunity.session.turn.advisor.TurnStoppedException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.chat.prompt.ChatOptions;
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
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Consumer;

public final class AgentSession {

    private static final String SYSTEM_PROMPT = "你是 Ping AI 助手，请清晰、准确地回答用户的问题。";

    private static final String METADATA_VERSION = "ping.version";
    private static final String METADATA_TITLE = "ping.title";
    private static final String DEFAULT_TITLE = "新会话";
    private static final String METADATA_PROVIDER = "ping.provider";
    private static final String METADATA_REASONING_EFFORT = "ping.reasoning_effort";
    static final String METADATA_WORKSPACE_ID = "ping.workspace_id";
    private static final String METADATA_ARCHIVED = "ping.archived";
    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");

    private final String sessionId;
    private final ChatClient chatClient;
    private final SessionService sessionService;
    private final SessionRepositoryAdapter sessionRepository;
    private final SessionHistoryReader historyReader;
    private final SessionStreamBroker streamBroker;
    private final ChatOptions modelOptions;
    private final Map<String, Object> metadata;
    private final TurnService turns;
    private final List<ToolCallback> tools;
    private final ReentrantLock lock = new ReentrantLock();
    private volatile RunningTurn running;

    private AgentSession(String sessionId, SessionService sessionService, SessionRepositoryAdapter sessionRepository,
                 SessionStreamBroker streamBroker, ChatClient chatClient, Workspace workspace,
                 ChatOptions modelOptions, String provider, String reasoningEffort, String title,
                 List<ToolCallback> tools) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId 不能为空");
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient 不能为空");
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService 不能为空");
        this.sessionRepository = Objects.requireNonNull(sessionRepository, "sessionRepository 不能为空");
        this.streamBroker = Objects.requireNonNull(streamBroker, "streamBroker 不能为空");
        this.tools = List.copyOf(Objects.requireNonNull(tools, "tools 不能为空"));
        Objects.requireNonNull(workspace, "workspace 不能为空");
        this.modelOptions = Objects.requireNonNull(modelOptions, "model 不能为空");
        this.historyReader = new SessionHistoryReader(this.sessionId, this.sessionRepository);
        this.turns = new TurnService(this.sessionService);

        Map<String, Object> values = new LinkedHashMap<>();
        values.put(SessionAttributes.PRINCIPAL_NAME, "default");
        values.put(SessionAttributes.AGENT_NAME, "ping-ai");
        values.put(SessionAttributes.AGENT_VERSION, "1.0.0");
        values.put(METADATA_VERSION, 1);
        values.put(METADATA_WORKSPACE_ID, workspace.id());
        values.put(METADATA_TITLE, StringUtils.hasText(title) ? title.trim() : DEFAULT_TITLE);
        values.put(METADATA_PROVIDER, provider);
        this.ifNotNull(values, SessionAttributes.AGENT_MODEL, modelOptions.getModel());
        this.ifNotNull(values, METADATA_REASONING_EFFORT, reasoningEffort);
        this.metadata = Map.copyOf(values);
    }

    static AgentSession create(String sessionId, SessionService sessionService, SessionRepositoryAdapter sessionRepository,
                               SessionStreamBroker streamBroker, ChatClient chatClient, Workspace workspace,
                               ChatOptions modelOptions, String provider, String reasoningEffort, String title,
                               List<ToolCallback> tools) {
        return new AgentSession(sessionId, sessionService, sessionRepository, streamBroker,
            chatClient, workspace, modelOptions, provider, reasoningEffort, title, tools);
    }

    public String sessionId() {
        return this.sessionId;
    }

    public void send(String text) {
        if (!StringUtils.hasText(text)) {
            throw new IllegalArgumentException("消息内容不能为空");
        }
        this.startTurn(turn -> this.executeMessage(turn, text));
    }

    public void approve(String questionId, List<ToolCallDecision> decisions) {
        if (!StringUtils.hasText(questionId)) {
            throw new IllegalArgumentException("questionId 不能为空");
        }
        List<ToolCallDecision> resolved = decisions == null ? List.of() : List.copyOf(decisions);
        this.requirePendingApproval(questionId);
        this.startTurn(turn -> this.executeApproval(turn, resolved));
    }

    public void cancel(String reason) {
        TurnStatus status = this.turns.status(this.sessionId);
        if (status.isRunning()) {
            this.turns.stop(this.sessionId, StringUtils.hasText(reason) ? reason : "用户取消");
        }
        RunningTurn current = this.running;
        if (current != null) {
            current.cancel();
        }
    }

    public SessionHistoryPage history(int offset, int limit) {
        return this.historyReader.history(offset, limit);
    }

    public SessionSnapshot snapshot() {
        Session session = this.sessionService.findById(this.sessionId);
        boolean archived = session != null
            && Boolean.parseBoolean(String.valueOf(session.metadata().getOrDefault(METADATA_ARCHIVED, false)));
        SessionSnapshot.Status status = this.toSnapshotStatus(this.turns.status(this.sessionId));
        return new SessionSnapshot(this.sessionId, archived,
            session != null ? session.createdAt() : null,
            session != null ? session.expiresAt() : null, status);
    }

    public Flux<SessionStreamEvent> stream() {
        return this.streamBroker.subscribe(this.sessionId);
    }

    public Flux<SessionStreamEvent> stream(long afterSeq) {
        return this.streamBroker.subscribe(this.sessionId, afterSeq);
    }

    private void startTurn(Consumer<RunningTurn> task) {
        RunningTurn next;
        this.lock.lock();
        try {
            if (this.running != null) {
                throw new IllegalStateException("当前会话已有正在运行的任务");
            }
            next = new RunningTurn();
            this.running = next;
        } finally {
            this.lock.unlock();
        }

        Thread thread = Thread.ofVirtual()
            .name("agent-session-" + this.sessionId)
            .unstarted(() -> {
                try {
                    task.accept(next);
                } finally {
                    this.lock.lock();
                    try {
                        if (this.running == next) {
                            this.running = null;
                        }
                    } finally {
                        this.lock.unlock();
                    }
                }
            });
        next.attach(thread);
        thread.start();
    }

    private void executeMessage(RunningTurn turn, String text) {
        try {
            this.chatClient.prompt()
                .options(this.modelOptions.mutate())
                .system(SYSTEM_PROMPT)
                .toolCallbacks(this.tools)
                .user(text)
                .advisors(a -> {
                    SessionAdvisors.session(this.sessionId).accept(a);
                    a.param(SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY, this.metadata);
                })
                .stream()
                .chatResponse()
                .map(response -> response.getResult() != null ? response.getResult().getOutput() : null)
                .filter(Objects::nonNull)
                .map(SessionStreamEvent.Delta::of)
                .takeUntilOther(turn.cancelSignal())
                .doOnNext(event -> this.streamBroker.publishEphemeral(this.sessionId, event))
                .blockLast();
        } catch (RuntimeException error) {
            this.handleStreamError(turn, error);
        }
    }

    private void requirePendingApproval(String questionId) {
        if (!this.turns.status(this.sessionId).isParked()) {
            throw new IllegalStateException("当前会话不在等待审批状态");
        }
        SessionEvent pending = this.turns.pendingQuestion(this.sessionId);
        if (pending == null || !Objects.equals(pending.getId(), questionId)) {
            throw new IllegalArgumentException("questionId 与当前待处理审批不一致");
        }
    }

    private void executeApproval(RunningTurn turn, List<ToolCallDecision> decisions) {
        ToolCallDecisions toolCallDecisions = ToolCallDecisions.of(decisions.toArray(ToolCallDecision[]::new));
        try {
            this.chatClient.prompt()
                .options(this.modelOptions.mutate())
                .toolCallbacks(this.tools)
                .advisors(a -> {
                    TurnStatusAdvisor.decisions(this.sessionId, toolCallDecisions).accept(a);
                    a.param(SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY, this.metadata);
                })
                .stream()
                .chatResponse()
                .map(response -> response.getResult() != null ? response.getResult().getOutput() : null)
                .filter(Objects::nonNull)
                .map(SessionStreamEvent.Delta::of)
                .takeUntilOther(turn.cancelSignal())
                .doOnNext(event -> this.streamBroker.publishEphemeral(this.sessionId, event))
                .blockLast();
        } catch (RuntimeException error) {
            this.handleStreamError(turn, error);
        }
    }

    private void handleStreamError(RunningTurn turn, RuntimeException error) {
        if (turn.isCancelled() || error instanceof TurnStoppedException) {
            return;
        }
        String code = error instanceof TurnInProgressException ? "SESSION_BUSY" : "LLM_ERROR";
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        try {
            this.sessionService.appendEvent(SessionEvent.builder()
                .sessionId(this.sessionId)
                .type(ERROR_EVENT_TYPE)
                .payload("code", code)
                .payload("message", message)
                .build());
        } catch (RuntimeException persistError) {
            this.streamBroker.publishEphemeral(this.sessionId, SessionStreamEvent.Error.of(code, message));
        }
    }

    private SessionSnapshot.Status toSnapshotStatus(TurnStatus turnStatus) {
        if (turnStatus.isParked()) {
            return SessionSnapshot.Status.WAITING_APPROVAL;
        }
        return turnStatus.isRunning() ? SessionSnapshot.Status.RUNNING : SessionSnapshot.Status.IDLE;
    }

    private void ifNotNull(Map<String, Object> values, String key, Object value) {
        if (value != null) {
            values.put(key, value);
        }
    }

    private final class RunningTurn {

        private final Sinks.Empty<Void> cancel = Sinks.empty();
        private final AtomicBoolean cancelled = new AtomicBoolean();
        private final AtomicReference<Thread> thread = new AtomicReference<>();

        void attach(Thread value) {
            this.thread.set(value);
            if (this.cancelled.get()) {
                value.interrupt();
            }
        }

        void cancel() {
            if (!this.cancelled.compareAndSet(false, true)) {
                return;
            }
            this.cancel.tryEmitEmpty();
            Thread current = this.thread.get();
            if (current != null) {
                current.interrupt();
            }
        }

        Mono<Void> cancelSignal() {
            return this.cancel.asMono();
        }

        boolean isCancelled() {
            return this.cancelled.get();
        }
    }
}
