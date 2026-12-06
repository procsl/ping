package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.agent.run.Action;
import cn.procsl.ping.boot.ai.agent.run.AgentRun;
import cn.procsl.ping.boot.ai.agent.run.Command;
import cn.procsl.ping.boot.ai.agent.run.Handler;
import cn.procsl.ping.boot.ai.agent.run.Snapshot;
import cn.procsl.ping.boot.ai.agent.run.Status;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

/**
 * Agent 流程：模型一步 -> 工具审批 -> 恢复执行 -> 继续模型。
 *
 * <p>当前状态与待审批上下文先放内存，后续可替换为持久化实现。</p>
 */
@Service
public class AgentService {

    private static final String SYSTEM_PROMPT =
        "你是一个简洁的工具型 Agent。需要时调用工具，回答使用中文。";

    private final ChatModel chatModel;
    private final SessionService sessions;
    private final CurrentTimeTool currentTimeTool;
    private final ToolCallingManager toolCallingManager;

    private final Map<String, Snapshot> states = new ConcurrentHashMap<>();
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Map<String, List<AssistantMessage.ToolCall>> calls = new ConcurrentHashMap<>();
    private final JpaRepository<AgentRun, String> runs;
    private final Handler<Flux<AgentEvent>> handler;
    private final Handler<AgentEvent> chatHandler;

    public AgentService(ChatModel chatModel, SessionService sessions,
                        CurrentTimeTool currentTimeTool,
                        ToolCallingManager toolCallingManager) {
        this(chatModel, sessions, currentTimeTool, toolCallingManager, null);
    }

    @Autowired
    public AgentService(ChatModel chatModel, SessionService sessions,
                        CurrentTimeTool currentTimeTool,
                        ToolCallingManager toolCallingManager,
                        JpaRepository<AgentRun, String> runs) {
        this.chatModel = chatModel;
        this.sessions = sessions;
        this.currentTimeTool = currentTimeTool;
        this.toolCallingManager = toolCallingManager;
        this.runs = runs;
        this.handler = new Handler<Flux<AgentEvent>>(this::load)
            .on(Action.SYNC, this::sync)
            .on(Action.SEND_MESSAGE, this::sendMessage)
            .on(Action.SUBMIT_TOOL_DECISION, this::submitDecision)
            .on(Action.CANCEL_RUN, this::cancel)
            .onConflict(this::conflict);

        this.chatHandler = new Handler<AgentEvent>(this::load)
            .on(Action.SYNC, this::syncEvent)
            .on(Action.SEND_MESSAGE, this::sendMessageSync)
            .on(Action.SUBMIT_TOOL_DECISION, this::submitDecisionSync)
            .on(Action.CANCEL_RUN, this::cancelEvent)
            .onConflict(this::conflictEvent);
    }

    /** 单入口。 */
    public Flux<AgentEvent> handle(Command command) {
        return handler.handle(command);
    }

    /** 普通对话，自动批准所有工具。 */
    public AgentResult chat(String sessionId, String text) {
        return chat(sessionId, text, (toolCallId, name, arguments) -> ToolDecision.approve());
    }

    /** 普通对话；工具执行前询问确认结果。 */
    public AgentResult chat(String sessionId, String text, ToolConfirmation confirm) {
        AgentEvent event = chatHandler.handle(
            Command.sendMessage(sessionId, text, null, null));

        while ("paused".equals(event.type())) {
            Snapshot current = event.snapshot();
            Pending pendingCall = pending.get(current.runId());
            if (pendingCall == null) {
                throw new IllegalStateException("待审批上下文不存在");
            }
            ToolDecision decision = confirm.confirm(
                current.toolCallId(), pendingCall.toolCall().name(), pendingCall.toolCall().arguments());
            event = chatHandler.handle(Command.submitDecision(
                current.sessionId(), current.pendingApprovalId(), current.toolCallId(),
                decision, null, null));
        }

        if ("error".equals(event.type())) {
            throw new IllegalStateException(event.message());
        }
        return event.result() == null
            ? new AgentResult("", null, List.of(), null, null)
            : event.result();
    }

    /** 兼容旧的布尔确认。 */
    public AgentResult chat(String sessionId, String text,
                            BiPredicate<String, String> confirm) {
        return chat(sessionId, text, (toolCallId, name, arguments) ->
            confirm.test(name, arguments) ? ToolDecision.approve() : ToolDecision.deny(null));
    }

    /** 流式对话，自动批准所有工具。 */
    public Flux<AgentEvent> stream(String sessionId, String text) {
        return stream(sessionId, text, (toolCallId, name, arguments) -> ToolDecision.approve());
    }

    /** 流式对话；确认通过回调完成，内部仍走单入口状态机。 */
    public Flux<AgentEvent> stream(String sessionId, String text, ToolConfirmation confirm) {
        return run(Command.sendMessage(sessionId, text, null, null), confirm);
    }

    /** 兼容旧的布尔确认。 */
    public Flux<AgentEvent> stream(String sessionId, String text,
                                   BiPredicate<String, String> confirm) {
        return stream(sessionId, text, (toolCallId, name, arguments) ->
            confirm.test(name, arguments) ? ToolDecision.approve() : ToolDecision.deny(null));
    }

    private Flux<AgentEvent> run(Command command, ToolConfirmation confirm) {
        return Flux.defer(() -> handle(command).concatWith(Flux.defer(() -> {
            Snapshot current = load(command);
            if (current.status() != Status.WAITING_TOOL_APPROVAL) {
                return Flux.empty();
            }
            Pending pendingCall = pending.get(current.runId());
            if (pendingCall == null) {
                return Flux.just(AgentEvent.error("待审批上下文不存在"));
            }
            ToolDecision decision = confirm.confirm(
                current.toolCallId(), pendingCall.toolCall().name(), pendingCall.toolCall().arguments());
            return run(Command.submitDecision(
                current.sessionId(), current.pendingApprovalId(), current.toolCallId(),
                decision, null, null), confirm);
        })));
    }

    private Snapshot load(Command command) {
        return loadState(command.sessionId());
    }

    private Snapshot loadState(String sessionId) {
        if (runs == null) {
            return states.getOrDefault(sessionId, Snapshot.idle(sessionId));
        }
        return runs.findAll().stream()
            .filter(run -> sessionId.equals(run.getSessionId()))
            .max(Comparator.comparing(AgentRun::getUpdatedAt))
            .map(AgentRun::toSnapshot)
            .orElse(Snapshot.idle(sessionId));
    }

    private void saveState(Snapshot snapshot) {
        if (runs == null) {
            states.put(snapshot.sessionId(), snapshot);
            return;
        }
        Instant now = Instant.now();
        AgentRun entity = runs.findById(snapshot.runId()).orElseGet(() -> {
            AgentRun created = new AgentRun();
            created.setRunId(snapshot.runId());
            created.setCreatedAt(now);
            return created;
        });
        entity.apply(snapshot);
        entity.setUpdatedAt(now);
        runs.save(entity);
    }

    private Flux<AgentEvent> sync(Snapshot current, Command command) {
        return Flux.just(AgentEvent.snapshot(current));
    }

    private Flux<AgentEvent> sendMessage(Snapshot current, Command command) {
        Snapshot running = new Snapshot(
            UUID.randomUUID().toString(), command.sessionId(), Status.RUNNING, null, null);
        saveState(running);
        return modelStep(running, prompt(command.sessionId(), command.text()));
    }

    private Flux<AgentEvent> submitDecision(Snapshot current, Command command) {
        Pending pendingCall = pending.get(current.runId());
        if (pendingCall == null) {
            return Flux.just(AgentEvent.error("没有待审批的工具调用"));
        }

        Snapshot running = new Snapshot(
            current.runId(), current.sessionId(), Status.RUNNING, null, current.toolCallId());
        saveState(running);
        try {
            return modelStep(running, resumePrompt(current, command));
        } catch (RuntimeException error) {
            return Flux.just(fail(running, error));
        }
    }

    private Flux<AgentEvent> cancel(Snapshot current, Command command) {
        Snapshot cancelled = new Snapshot(
            current.runId(), current.sessionId(), Status.CANCELLED, null, current.toolCallId());
        saveState(cancelled);
        pending.remove(current.runId());
        return Flux.just(AgentEvent.snapshot(cancelled));
    }

    private Flux<AgentEvent> conflict(Snapshot current, Command command) {
        return Flux.just(AgentEvent.error("状态冲突，当前状态: "
            + (current == null || current.isIdle() ? "IDLE" : current.status())));
    }

    private AgentEvent syncEvent(Snapshot current, Command command) {
        return AgentEvent.snapshot(current);
    }

    private AgentEvent sendMessageSync(Snapshot current, Command command) {
        Snapshot running = new Snapshot(
            UUID.randomUUID().toString(), command.sessionId(), Status.RUNNING, null, null);
        saveState(running);
        return modelStepSync(running, prompt(command.sessionId(), command.text()));
    }

    private AgentEvent submitDecisionSync(Snapshot current, Command command) {
        Snapshot running = new Snapshot(
            current.runId(), current.sessionId(), Status.RUNNING, null, current.toolCallId());
        saveState(running);
        try {
            return modelStepSync(running, resumePrompt(current, command));
        } catch (RuntimeException error) {
            return fail(running, error);
        }
    }

    private AgentEvent cancelEvent(Snapshot current, Command command) {
        Snapshot cancelled = new Snapshot(
            current.runId(), current.sessionId(), Status.CANCELLED, null, current.toolCallId());
        saveState(cancelled);
        pending.remove(current.runId());
        calls.remove(current.runId());
        return AgentEvent.snapshot(cancelled);
    }

    private AgentEvent conflictEvent(Snapshot current, Command command) {
        return AgentEvent.error("状态冲突，当前状态: "
            + (current == null || current.isIdle() ? "IDLE" : current.status()));
    }

    private Prompt resumePrompt(Snapshot current, Command command) {
        Pending pendingCall = pending.get(current.runId());
        if (pendingCall == null) {
            throw new IllegalStateException("没有待审批的工具调用");
        }
        ToolDecision decision = command.decision();
        ToolCallDecision callDecision;
        if (decision != null && decision.approved()) {
            callDecision = ToolCallDecision.allow(current.toolCallId());
        } else {
            String message = decision == null ? null : decision.message();
            if (message == null || message.isBlank()) {
                message = "用户拒绝执行工具 " + pendingCall.toolCall().name();
            }
            callDecision = ToolCallDecision.deny(current.toolCallId(), message);
        }
        ToolExecutionResult result = toolCallingManager.executeToolCalls(
            pendingCall.prompt(), pendingCall.response(), ToolCallDecisions.of(callDecision));
        return new Prompt(result.conversationHistory(), pendingCall.prompt().getOptions());
    }

    private AgentEvent modelStepSync(Snapshot running, Prompt prompt) {
        try {
            return finish(running, prompt, chatModel.call(prompt));
        } catch (RuntimeException error) {
            return fail(running, error);
        }
    }

    private Flux<AgentEvent> modelStep(Snapshot running, Prompt prompt) {
        AtomicReference<ChatResponse> aggregated = new AtomicReference<>();
        Flux<ChatResponse> stream = new MessageAggregator()
            .aggregate(chatModel.stream(prompt), aggregated::set);
        return stream
            .flatMap(response -> Flux.fromIterable(deltas(response)))
            .concatWith(Mono.fromSupplier(() -> finish(running, prompt, aggregated.get())))
            .onErrorResume(error -> Flux.just(fail(running, error)));
    }

    private List<AgentEvent> deltas(ChatResponse response) {
        if (response == null || response.getResult() == null
            || response.getResult().getOutput() == null) {
            return List.of();
        }
        AssistantMessage message = response.getResult().getOutput();
        List<AgentEvent> events = new ArrayList<>();
        if (message.getText() != null && !message.getText().isEmpty()) {
            events.add(AgentEvent.content(message.getText()));
        }
        String reasoning = reasoning(message);
        if (reasoning != null && !reasoning.isEmpty()) {
            events.add(AgentEvent.reasoning(reasoning));
        }
        return events;
    }

    private AgentEvent finish(Snapshot running, Prompt prompt, ChatResponse response) {
        if (response == null || response.getResult() == null
            || response.getResult().getOutput() == null) {
            return fail(running, new IllegalStateException("模型未返回结果"));
        }

        AssistantMessage assistant = response.getResult().getOutput();
        sessions.appendMessage(running.sessionId(), assistant);

        List<AssistantMessage.ToolCall> allCalls = new ArrayList<>(
            calls.getOrDefault(running.runId(), List.of()));
        allCalls.addAll(assistant.getToolCalls());
        calls.put(running.runId(), allCalls);
        AgentResult result = result(assistant, response, allCalls);

        if (assistant.hasToolCalls()) {
            AssistantMessage.ToolCall call = assistant.getToolCalls().get(0);
            String approvalId = "a" + UUID.randomUUID();
            Snapshot waiting = new Snapshot(
                running.runId(), running.sessionId(), Status.WAITING_TOOL_APPROVAL,
                approvalId, call.id());
            pending.put(running.runId(), new Pending(prompt, response, call));
            saveState(waiting);
            return AgentEvent.paused(waiting, result);
        }

        Snapshot completed = new Snapshot(
            running.runId(), running.sessionId(), Status.COMPLETED, null, null);
        saveState(completed);
        pending.remove(running.runId());
        calls.remove(running.runId());
        return AgentEvent.done(result);
    }

    private AgentEvent fail(Snapshot running, Throwable error) {
        Snapshot failed = new Snapshot(
            running.runId(), running.sessionId(), Status.FAILED, null, null);
        saveState(failed);
        pending.remove(running.runId());
        return AgentEvent.error(error.getMessage());
    }

    private Prompt prompt(String sessionId, String text) {
        sessions.findOrCreate(CreateSessionRequest.builder()
            .id(sessionId)
            .metadata(Map.of("agent", "true"))
            .build());

        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(SYSTEM_PROMPT));
        messages.addAll(sessions.getActiveMessages(sessionId));

        UserMessage user = new UserMessage(text);
        messages.add(user);
        sessions.appendMessage(sessionId, user);

        ToolCallback[] callbacks = ToolCallbacks.from(currentTimeTool);
        OpenAiChatOptions options = chatModel.getDefaultOptions() instanceof OpenAiChatOptions defaults
            ? defaults.mutate().toolCallbacks(callbacks).build()
            : OpenAiChatOptions.builder().toolCallbacks(callbacks).build();
        return new Prompt(messages, options);
    }

    private static AgentResult result(AssistantMessage message, ChatResponse response,
                                      List<AssistantMessage.ToolCall> toolCalls) {
        Usage usage = response.getMetadata() == null ? null : response.getMetadata().getUsage();
        String finishReason = response.getResult() == null
            || response.getResult().getMetadata() == null
            ? null : response.getResult().getMetadata().getFinishReason();
        return new AgentResult(
            message.getText(), reasoning(message), toolCalls, usage, finishReason);
    }

    private static String reasoning(AssistantMessage message) {
        if (message.getReasoning() == null) {
            return null;
        }
        return message.getReasoning().stream()
            .map(ReasoningPart::text)
            .filter(Objects::nonNull)
            .collect(Collectors.joining());
    }

    private record Pending(Prompt prompt, ChatResponse response, AssistantMessage.ToolCall toolCall) {
    }

    /** 结果保留模型返回的全部字段。 */
    public record AgentResult(
        String content,
        String reasoning,
        List<AssistantMessage.ToolCall> toolCalls,
        Usage usage,
        String finishReason
    ) {
    }

    /** 工具执行决定：是否执行，以及可选的用户备注。 */
    public record ToolDecision(boolean approved, String message) {

        public static ToolDecision approve() {
            return new ToolDecision(true, null);
        }

        public static ToolDecision approve(String message) {
            return new ToolDecision(true, message);
        }

        public static ToolDecision deny(String message) {
            return new ToolDecision(false, message);
        }
    }

    /** 工具确认回调：工具 id、名称、参数 -> 执行决定。 */
    @FunctionalInterface
    public interface ToolConfirmation {
        ToolDecision confirm(String toolCallId, String name, String arguments);
    }

    /** 流式事件。 */
    public record AgentEvent(
        String type,
        String content,
        String reasoning,
        AgentResult result,
        Snapshot snapshot,
        String message
    ) {

        public static AgentEvent content(String delta) {
            return new AgentEvent("content", delta, null, null, null, null);
        }

        public static AgentEvent reasoning(String delta) {
            return new AgentEvent("reasoning", null, delta, null, null, null);
        }

        public static AgentEvent done(AgentResult result) {
            return new AgentEvent("done", null, null, result, null, null);
        }

        public static AgentEvent paused(Snapshot snapshot, AgentResult result) {
            return new AgentEvent("paused", null, null, result, snapshot, null);
        }

        public static AgentEvent snapshot(Snapshot snapshot) {
            return new AgentEvent("snapshot", null, null, null, snapshot, null);
        }

        public static AgentEvent error(String message) {
            return new AgentEvent("error", null, null, null, null, message);
        }
    }
}
