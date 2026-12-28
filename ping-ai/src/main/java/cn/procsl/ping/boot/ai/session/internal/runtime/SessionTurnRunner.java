package cn.procsl.ping.boot.ai.session.internal.runtime;

import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.permission.PermissionEffect;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.session.RuntimeEnvironment;
import cn.procsl.ping.boot.ai.session.command.Message;
import cn.procsl.ping.boot.ai.session.internal.inbox.InboxAdvisor;
import cn.procsl.ping.boot.ai.session.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.session.internal.turn.PermissionToolCallback;
import cn.procsl.ping.boot.ai.session.internal.turn.SteerAdvisor;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;

public final class SessionTurnRunner {

    private static final Duration TURN_TIMEOUT = Duration.ofMinutes(30);
    private static final String DEFAULT_SYSTEM_PROMPT = "你是一个简洁的工具型 Agent，需要时调用工具，回答使用中文。";

    private final SessionService sessions;
    private final TurnService turns;
    private final SessionStore store;
    private final InboxAdvisor inbox;
    private final BiFunction<String, List<PermissionRule>, RuntimeEnvironment> environmentLoader;
    private final SessionStreams streams = new SessionStreams();
    private volatile Consumer<String> wakeupListener = id -> { };

    public SessionTurnRunner(SessionService sessions, TurnService turns, SessionStore store,
                             BiFunction<String, List<PermissionRule>, RuntimeEnvironment> environmentLoader) {
        this.sessions = sessions;
        this.turns = turns;
        this.store = store;
        this.environmentLoader = environmentLoader;
        this.inbox = new InboxAdvisor(sessions, turns, this::dispatchQueued);
    }

    public void setWakeupListener(Consumer<String> listener) {
        Consumer<String> target = listener == null ? id -> { } : listener;
        this.wakeupListener = target;
        this.inbox.setStateChangedListener(target);
    }

    public InboxAdvisor inbox() {
        return inbox;
    }

    public Flux<TimelineEvent<?>> liveDeltas(String sessionId) {
        return streams.deltas(sessionId);
    }

    public String startMessage(String sessionId, Message message) {
        String turnId = UUID.randomUUID().toString();
        launch(sessionId, message.text(), message.fileIds(), message.commandId(), message.permissionRules(), null, turnId);
        return turnId;
    }

    public String startApproval(String sessionId, ToolCallDecisions decisions) {
        String turnId = UUID.randomUUID().toString();
        launch(sessionId, null, List.of(), null, List.of(), decisions, turnId);
        return turnId;
    }

    public void cancelLocal(String sessionId, String turnId) {
        streams.cancel(sessionId, turnId);
    }

    public void closeSession(String sessionId) {
        streams.closeSession(sessionId);
    }

    public void close() {
        streams.close();
    }

    private void dispatchQueued(InboxAdvisor.Queued queued) {
        String sessionId = queued.sessionId();
        if (inbox.isPaused(sessionId)) {
            inbox.prepend(sessionId, List.of(queued.entry()));
            return;
        }
        TurnStatus status = turns.status(sessionId);
        if (status != null && (status.isRunning() || status.isParked())) {
            inbox.prepend(sessionId, List.of(queued.entry()));
            return;
        }
        startMessage(sessionId, queued.message());
    }

    private void launch(String sessionId, String text, List<String> fileIds, String commandId,
                        List<PermissionRule> extraRules, ToolCallDecisions decisions, String turnId) {
        Sinks.Empty<Void> cancellation = streams.newCancellation(sessionId, turnId);
        Thread.startVirtualThread(() -> {
            try {
                buildStream(sessionId, text, fileIds, commandId, extraRules, decisions, turnId, cancellation)
                    .blockLast(TURN_TIMEOUT);
            } catch (RuntimeException ignored) {
            } finally {
                streams.clearCancellation(sessionId, turnId, cancellation);
                wakeupListener.accept(sessionId);
            }
        });
    }

    private Flux<ChatClientResponse> buildStream(String sessionId, String text, List<String> fileIds,
                                                 String commandId, List<PermissionRule> extraRules,
                                                 ToolCallDecisions decisions, String turnId,
                                                 Sinks.Empty<Void> cancellation) {
        RuntimeEnvironment env = environmentLoader.apply(sessionId, extraRules);
        TurnStreamAdvisor streamAdvisor = new TurnStreamAdvisor(sessionId, turnId, store, turns, streams,
            () -> wakeupListener.accept(sessionId));
        List<ToolCallback> tools = env.tools().stream()
            .map(tool -> (ToolCallback) new PermissionToolCallback(tool, env.policy()))
            .toList();

        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, metadata) ->
                env.policy().effectOf(call.name(), call.arguments(), metadata) == PermissionEffect.ASK)
            .toolExecutionExceptionProcessor(ToolErrors::format)
            .resolutionFallbackEnabled(false)
            .build();

        SteerAdvisor steerAdvisor = new SteerAdvisor(turns,
            id -> inbox.peekSteers(id).stream()
                .map(entry -> new SteerAdvisor.Steer(entry.itemId(), entry.text(), entry.fileIds()))
                .toList(),
            (id, itemIds) -> inbox.removeAll(id, itemIds, "STEERED"));

        ChatClient chatClient = ChatClient.builder(env.model())
            .defaultSystem(StringUtils.hasText(env.systemPrompt()) ? env.systemPrompt() : DEFAULT_SYSTEM_PROMPT)
            .defaultAdvisors(TurnAdvisors.builder(sessions)
                .toolCallingManager(manager)
                .sessionAdvisors(session -> session.compaction(new TurnCountTrigger(20),
                    WindowCompactionStrategy.builder().lastTurns(10).build()))
                .build())
            .defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(manager).build())
            .defaultAdvisors(List.of(inbox, streamAdvisor, steerAdvisor))
            .build();

        ChatClient.ChatClientRequestSpec spec = chatClient.prompt().toolCallbacks(tools);
        if (decisions != null) {
            spec.advisors(TurnStatusAdvisor.decisions(sessionId, decisions));
        } else {
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (!fileIds.isEmpty()) metadata.put(MediaFileService.FILE_IDS_METADATA, fileIds);
            if (commandId != null) metadata.put(SessionStore.COMMAND_ID_METADATA, commandId);
            spec.messages(List.of(UserMessage.builder().text(text == null ? "" : text).metadata(metadata).build()));
            spec.advisors(SessionAdvisors.session(sessionId));
        }
        spec.advisors(TurnStatusAdvisor.runId(turnId));

        return spec.stream().chatClientResponse().takeUntilOther(cancellation.asMono());
    }
}
