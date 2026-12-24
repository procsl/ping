package cn.procsl.ping.boot.ai.core;

import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Agent 主流程：基于 Spring AI ChatClient 执行对话、工具审批、暂停恢复与取消。
 */
@Service
public class AgentService implements AgentSessionService {

    private static final String SYSTEM_PROMPT =
        "你是一个简洁的工具型 Agent，需要时调用工具，回答使用中文。";

    private final SessionService sessions;
    private final TurnService turns;
    private final ChatClient chatClient;
    private final Map<String, Sinks.Empty<Void>> cancellations = new ConcurrentHashMap<>();

    public AgentService(ChatModel chatModel, SessionService sessions, TurnService turns,
                        ToolCallingManager tools, List<ToolCallbackProvider> providers) {
        this.sessions = Objects.requireNonNull(sessions, "sessionService 不能为空");
        this.turns = Objects.requireNonNull(turns, "turnService 不能为空");
        ToolCallingManager toolCallingManager = Objects.requireNonNull(tools, "tools 不能为空");
        this.chatClient = ChatClient.builder(Objects.requireNonNull(chatModel, "chatModel 不能为空"))
            .defaultSystem(SYSTEM_PROMPT)
            .defaultTools(callbacks(providers).toArray())
            .defaultAdvisors(TurnAdvisors.builder(this.sessions)
                .toolCallingManager(toolCallingManager)
                .build())
            .defaultAdvisors(ToolCallingAdvisor.builder()
                .toolCallingManager(toolCallingManager)
                .build())
            .build();
    }

    /**
     * 发送消息并流式返回 Agent 事件；工具调用暂停时通过 confirmation 收集决定并恢复。
     *
     * @param sessionId 会话 ID
     * @param text 用户消息
     * @param confirmation 工具调用确认回调
     * @return Agent 事件流
     */
    @Override
    public Flux<AgentEvent> chat(String sessionId, String text, AgentSessionService.ToolConfirmation confirmation) {
        requireSession(sessionId);
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("text 不能为空");
        }
        Objects.requireNonNull(confirmation, "confirmation 不能为空");
        String runId = UUID.randomUUID().toString();
        Sinks.Empty<Void> cancellation = Sinks.empty();
        cancellations.putIfAbsent(sessionId, cancellation);
        Flux<AgentEvent> events = execute(sessionId, runId, text, confirmation, null, List.of(), true)
            .onErrorResume(error -> Flux.just(LlmEvents.error(error)))
            .takeUntilOther(cancellation.asMono());
        return events.doFinally(signal -> cancellations.remove(sessionId, cancellation));
    }

    /**
     * 取消会话当前运行。
     *
     * @param sessionId 会话 ID
     */
    @Override
    public void cancel(String sessionId) {
        requireSession(sessionId);
        turns.stop(sessionId, "用户取消");
        Sinks.Empty<Void> cancellation = cancellations.remove(sessionId);
        if (cancellation != null) {
            cancellation.tryEmitEmpty();
        }
    }

    private Flux<AgentEvent> execute(String sessionId, String runId, String text,
                                     AgentSessionService.ToolConfirmation confirmation,
                                     ToolCallDecisions resumeDecisions,
                                     List<AssistantMessage.ToolCall> pendingCalls, boolean newTurn) {
        return Flux.defer(() -> {
            Queue<AgentEvent> toolEvents = new ConcurrentLinkedQueue<>();
            ToolResultObserver observer = pendingCalls.isEmpty()
                ? null : new ToolResultObserver(pendingCalls, toolEvents);
            ChatClient.ChatClientRequestSpec spec = chatClient.prompt();
            if (newTurn) {
                spec.user(text);
                spec.advisors(SessionAdvisors.session(sessionId));
            } else {
                spec.advisors(TurnStatusAdvisor.decisions(sessionId, resumeDecisions));
            }
            spec.advisors(TurnStatusAdvisor.runId(runId));
            if (observer != null) {
                spec.advisors(advisors -> advisors.advisors(observer));
            }
            AtomicReference<ChatResponse> paused = new AtomicReference<>();
            return spec.stream().chatClientResponse()
                .concatMapIterable(response -> {
                    List<AgentEvent> events = new ArrayList<>();
                    drain(toolEvents, events);
                    ChatResponse chat = response.chatResponse();
                    if (chat != null && ToolCallDecisions.isAwaitingDecision(chat)) {
                        paused.set(chat);
                    }
                    events.addAll(LlmEvents.fromResponse(chat));
                    return events;
                })
                .concatWith(Flux.defer(() -> {
                    List<AgentEvent> tail = new ArrayList<>();
                    drain(toolEvents, tail);
                    ChatResponse pausedResponse = paused.get();
                    if (pausedResponse == null) {
                        tail.add(LlmEvents.done());
                        return Flux.fromIterable(tail);
                    }
                    Flux<AgentEvent> continuation = Flux.defer(() -> {
                        AssistantMessage reply = pausedResponse.getResult().getOutput();
                        ToolCallDecisions decisions = decisions(reply, pausedResponse, confirmation);
                        return execute(sessionId, runId, null, confirmation, decisions,
                            reply.getToolCalls(), false);
                    }).subscribeOn(Schedulers.boundedElastic());
                    return Flux.concat(Flux.fromIterable(tail), continuation);
                }));
        });
    }

    private void requireSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        if (sessions.findById(sessionId) == null) {
            throw new IllegalArgumentException("会话不存在: " + sessionId);
        }
    }

    private static ToolCallDecisions decisions(AssistantMessage reply, ChatResponse paused,
                                               AgentSessionService.ToolConfirmation confirmation) {
        List<AssistantMessage.ToolCall> calls = reply.getToolCalls();
        List<String> keys = ToolCallDecisions.toolCallKeys(reply);
        Set<String> awaiting = new HashSet<>(ToolCallDecisions.awaitingDecision(paused));
        List<ToolCallDecision> decisions = new ArrayList<>(calls.size());
        for (int index = 0; index < calls.size(); index++) {
            AssistantMessage.ToolCall call = calls.get(index);
            String key = keys.get(index);
            if (!awaiting.contains(key)) {
                decisions.add(ToolCallDecision.allow(key));
                continue;
            }
            AgentSessionService.ToolDecision decision = Objects.requireNonNull(
                confirmation.confirm(key, call.name(), call.arguments()), "工具决定不能为空");
            if (!key.equals(decision.toolCallId())) {
                throw new IllegalArgumentException("工具决定与调用不匹配: " + key);
            }
            if (decision.approved()) {
                decisions.add(ToolCallDecision.allow(key));
            } else {
                String message = decision.message();
                decisions.add(message == null || message.isBlank()
                    ? ToolCallDecision.deny(key) : ToolCallDecision.deny(key, message));
            }
        }
        return new ToolCallDecisions(decisions);
    }

    private static void drain(Queue<AgentEvent> source, List<AgentEvent> target) {
        AgentEvent event;
        while ((event = source.poll()) != null) {
            target.add(event);
        }
    }

    private static List<ToolCallback> callbacks(List<ToolCallbackProvider> providers) {
        List<ToolCallback> callbacks = new ArrayList<>();
        if (providers != null) {
            providers.forEach(provider -> callbacks.addAll(List.of(provider.getToolCallbacks())));
        }
        callbacks.addAll(List.of(ToolCallbacks.from(new CurrentTimeTool())));
        return List.copyOf(callbacks);
    }
}
