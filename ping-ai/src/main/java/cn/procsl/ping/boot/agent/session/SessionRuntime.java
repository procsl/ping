package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionCommand;
import cn.procsl.ping.boot.agent.session.value.SessionSnapshot;
import cn.procsl.ping.boot.agent.session.value.SessionSpecification;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import cn.procsl.ping.boot.ai.session.output.HistoryPage;
import lombok.AccessLevel;
import lombok.Getter;
import org.springaicommunity.session.turn.TurnInProgressException;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStoppedException;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.session.SessionAttributes;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

@Getter
public class SessionRuntime {

    private static final String SYSTEM_PROMPT = "你是 Ping AI 助手，请清晰、准确地回答用户的问题。";

    private static final String MATE_VERSION = "ping.version";
    private static final String MATE_TITLE = "ping.title";
    private static final String DEFAULT_TITLE = "新会话";
    private static final String MATE_REASONING_EFFORT = "ping.reasoning_effort";
    private static final String MATE_WORKSPACE_ID = "ping.workspace_id";
    private static final String MATE_PARENT_SESSION_ID = "ping.parent_session_id";

    private final String sessionId;
    private final ChatClient chatClient;
    @Getter(AccessLevel.NONE)
    private final OpenAiChatOptions modelOptions;
    @Getter(AccessLevel.NONE)
    private final Map<String, Object> metadata;
    @Getter(AccessLevel.NONE)
    private final TurnService turns;
    @Getter(AccessLevel.NONE)
    private final AtomicReference<Sinks.Empty<Void>> activeCancel = new AtomicReference<>();
    @Getter(AccessLevel.NONE)
    private final SessionChannel channel = new SessionChannel();

    SessionRuntime(String sessionId, SessionService sessionService, ChatClient chatClient,
                   SessionSpecification specification) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId 不能为空");
        Objects.requireNonNull(sessionService, "sessionService 不能为空");
        this.chatClient = Objects.requireNonNull(chatClient, "chatClient 不能为空");
        Objects.requireNonNull(specification, "specification 不能为空");
        this.modelOptions = specification.model();
        this.turns = new TurnService(sessionService);

        Map<String, Object> values = new LinkedHashMap<>();
        values.put(SessionAttributes.PRINCIPAL_NAME, "default");
        values.put(SessionAttributes.AGENT_NAME, "ping-ai");
        values.put(SessionAttributes.AGENT_VERSION, "1.0.0");
        values.put(MATE_VERSION, 1);
        values.put(MATE_TITLE, StringUtils.hasText(specification.title()) ? specification.title() : DEFAULT_TITLE);

        OpenAiChatOptions model = specification.model();
        if (StringUtils.hasText(model.getModel())) {
            values.put(SessionAttributes.AGENT_MODEL, model.getModel());
        }
        if (StringUtils.hasText(model.getReasoningEffort())) {
            values.put(MATE_REASONING_EFFORT, model.getReasoningEffort());
        }
        values.put(MATE_WORKSPACE_ID, specification.workspace().id());
        if (StringUtils.hasText(specification.parentSessionId())) {
            values.put(MATE_PARENT_SESSION_ID, specification.parentSessionId());
        }
        this.metadata = Map.copyOf(values);
    }

    public void submit(SessionCommand command) {
        if (command instanceof SessionCommand.Cancel cancel) {
            this.cancelTurn(cancel.reason());
            return;
        }
        if (!(command instanceof SessionCommand.Message message)) {
            throw new IllegalArgumentException("暂不支持的命令类型: " + command.getClass().getSimpleName());
        }
        if (!StringUtils.hasText(message.text())) {
            throw new IllegalArgumentException("消息内容不能为空");
        }

        Sinks.Empty<Void> cancel = Sinks.empty();
        do {
            Sinks.Empty<Void> current = this.activeCancel.get();
            if (current != null) {
                throw new IllegalStateException("当前会话已有正在运行的任务");
            }
        } while (!this.activeCancel.compareAndSet(null, cancel));

        this.channel.publish(SessionStreamEvent.Ack.of(message.commandId()));
        this.chatClient.prompt()
            .options(this.modelOptions.mutate())
            .system(SYSTEM_PROMPT)
            .user(message.text())
            .advisors(a -> {
                SessionAdvisors.session(this.sessionId).accept(a);
                a.param(SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY, this.metadata);
            })
            .stream()
            .content()
            .takeUntilOther(cancel.asMono())
            .map(SessionStreamEvent.TextDelta::of)
            .doFinally(signal -> this.activeCancel.compareAndSet(cancel, null))
            .subscribe(this.channel::publish, this::publishStreamError);
    }

    public Flux<SessionStreamEvent> stream() {
        return this.channel.stream();
    }

    public HistoryPage history(int offset, int limit) {
        return null;
    }

    public SessionSnapshot snapshot() {
        return null;
    }

    private void cancelTurn(String reason) {
        TurnStatus status = this.turns.status(this.sessionId);
        if (status != null && status.isRunning()) {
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
}
