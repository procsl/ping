package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.core.tool.AddTool;
import cn.procsl.ping.boot.ai.core.tool.AskUserTool;
import cn.procsl.ping.boot.ai.core.tool.BookFlightTool;
import cn.procsl.ping.boot.ai.core.tool.CurrentTimeTool;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/**
 * 服务端 Agent 运行时：模型调用、工具循环、暂停/恢复、中断、事件日志与断线回放。
 * 前端只消费事件和提交决定，不拥有执行状态。
 */
@Service
public class RunService {

    private static final String SYSTEM_PROMPT = """
        你是一个简洁的中文助手。需要当前时间时调用 getCurrentTime，需要计算加法时调用 add。
        需要用户确认的操作调用 bookFlight；需要用户补充信息时调用 askUser。
        回答尽量简短。
        """;

    private static final Set<String> HUMAN_TOOLS = Set.of("askUser");
    private static final int MAX_ROUNDS = 10;

    private final ChatModel chatModel;
    private final SessionService sessionService;
    private final ToolCallingManager toolCallingManager;
    private final ToolCallingChatOptions toolOptions;
    private final ExecutorService runExecutor;

    private final Map<String, RunState> runs = new ConcurrentHashMap<>();
    private final Map<String, RunState> latestRunBySession = new ConcurrentHashMap<>();
    private final Map<String, String> runByRequestId = new ConcurrentHashMap<>();

    public RunService(
        ChatModel chatModel,
        SessionService sessionService,
        ToolCallingManager toolCallingManager,
        CurrentTimeTool currentTimeTool,
        AddTool addTool,
        BookFlightTool bookFlightTool,
        AskUserTool askUserTool,
        ExecutorService runExecutor
    ) {
        this.chatModel = chatModel;
        this.sessionService = sessionService;
        this.toolCallingManager = toolCallingManager;
        this.runExecutor = runExecutor;
        ToolCallback[] callbacks = ToolCallbacks.from(
            currentTimeTool, addTool, bookFlightTool, askUserTool);
        this.toolOptions = ToolCallingChatOptions.builder()
            .toolCallbacks(List.of(callbacks))
            .build();
    }

    /**
     * 启动一轮 run。同一个 requestId 幂等；同一 session 的 RUNNING/WAITING_TOOL run 会拒绝新消息。
     */
    public String start(String sessionId, String text, String requestId) {
        requireText(sessionId, "sessionId");
        requireText(text, "text");
        String req = (requestId == null || requestId.isBlank())
            ? UUID.randomUUID().toString()
            : requestId;

        String existing = runByRequestId.get(req);
        if (existing != null) {
            return existing;
        }

        RunState latest = latestRunBySession.get(sessionId);
        if (latest != null
            && (latest.status() == RunStatus.RUNNING || latest.status() == RunStatus.WAITING_TOOL)) {
            throw new IllegalStateException("session 已有进行中的 run: " + latest.runId());
        }

        sessionService.findOrCreate(CreateSessionRequest.builder().id(sessionId).build());
        ensureNoOpenToolCalls(sessionId);
        sessionService.appendMessage(sessionId, new UserMessage(text));

        RunState run = new RunState(UUID.randomUUID().toString(), sessionId, req);
        runs.put(run.runId(), run);
        latestRunBySession.put(sessionId, run);
        runByRequestId.put(req, run.runId());

        Map<String, Object> started = new LinkedHashMap<>();
        started.put("runId", run.runId());
        started.put("sessionId", sessionId);
        started.put("requestId", req);
        run.publish("run_started", started);

        runExecutor.submit(() -> runLoop(run));
        return run.runId();
    }

    public String latestRunId(String sessionId) {
        RunState run = latestRunBySession.get(sessionId);
        if (run == null) {
            throw new IllegalArgumentException("session 没有 run: " + sessionId);
        }
        return run.runId();
    }

    public Map<String, Object> summary(String runId) {
        return requireRun(runId).summary();
    }

    RunState run(String runId) {
        return requireRun(runId);
    }

    public void subscribe(String runId, long lastSeq, Consumer<RunEvent> subscriber) {
        requireRun(runId).subscribe(lastSeq, subscriber);
    }

    public void unsubscribe(String runId, Consumer<RunEvent> subscriber) {
        RunState run = runs.get(runId);
        if (run != null) {
            run.unsubscribe(subscriber);
        }
    }

    /** 提交一个工具确认决定；所有 awaiting 调用都有决定后自动恢复。 */
    public void decide(String runId, String toolCallId, boolean allowed, String message) {
        RunState run = requireRun(runId);
        synchronized (run.lock()) {
            PausedState paused = requirePaused(run, PauseReason.TOOL_CONFIRMATION);
            requireAwaiting(paused, toolCallId);

            ToolCallDecision decision = allowed
                ? ToolCallDecision.allow(toolCallId)
                : (message == null || message.isBlank()
                    ? ToolCallDecision.deny(toolCallId)
                    : ToolCallDecision.deny(toolCallId, message));
            run.decisions().put(toolCallId, decision);

            if (allDecided(run, paused)) {
                List<ToolCallDecision> decisions = paused.awaiting().stream()
                    .map(run.decisions()::get)
                    .toList();
                run.paused(null);
                run.status(RunStatus.RUNNING);
                runExecutor.submit(() -> resumeConfirmation(run, paused, decisions));
            }
        }
    }

    /** 提交一个用户输入；所有 awaiting 人机工具都有输入后自动恢复。 */
    public void input(String runId, String toolCallId, String input) {
        RunState run = requireRun(runId);
        synchronized (run.lock()) {
            PausedState paused = requirePaused(run, PauseReason.TOOL_INPUT);
            requireAwaiting(paused, toolCallId);
            run.inputs().put(toolCallId, input == null ? "" : input);

            if (allInput(run, paused)) {
                run.paused(null);
                run.status(RunStatus.RUNNING);
                runExecutor.submit(() -> resumeInput(run, paused));
            }
        }
    }

    /** 显式中断。断线不会调用这里；只有客户端明确发送 interrupt 才会取消模型流。 */
    public void interrupt(String runId, String reason) {
        RunState run = requireRun(runId);
        synchronized (run.lock()) {
            if (run.status() == RunStatus.COMPLETED
                || run.status() == RunStatus.INTERRUPTED
                || run.status() == RunStatus.FAILED) {
                return;
            }
            run.requestInterrupt(reason == null || reason.isBlank() ? "user_cancelled" : reason);
            Sinks.Empty<Void> signal = run.interruptSignal();
            if (signal != null) {
                signal.tryEmitEmpty();
            }
            if (run.status() == RunStatus.WAITING_TOOL) {
                markInterrupted(run);
            }
        }
    }

    private void runLoop(RunState run) {
        try {
            int rounds = 0;
            while (run.status() == RunStatus.RUNNING) {
                if (run.interruptRequested()) {
                    markInterrupted(run);
                    return;
                }
                if (++rounds > MAX_ROUNDS) {
                    fail(run, "工具循环超过最大轮数 " + MAX_ROUNDS);
                    return;
                }

                Prompt prompt = buildPrompt(run.sessionId());
                StreamResult stream = stream(run, prompt);
                if (stream == null) {
                    markInterrupted(run);
                    return;
                }

                ChatResponse response = stream.response();
                if (response == null || response.getResult() == null
                    || response.getResult().getOutput() == null) {
                    fail(run, "模型没有返回有效响应");
                    return;
                }

                AssistantMessage assistant = response.getResult().getOutput();
                sessionService.appendMessage(run.sessionId(), assistant);

                ChatResponse decisionChunk = stream.lastChunk() != null
                    ? stream.lastChunk()
                    : response;
                List<String> awaiting = ToolCallDecisions.awaitingDecision(decisionChunk);
                if (!awaiting.isEmpty()) {
                    pause(run, prompt, response, assistant, awaiting);
                    return;
                }

                if (assistant.hasToolCalls()) {
                    executeTools(run, prompt, response);
                    if (run.status() != RunStatus.RUNNING) {
                        return;
                    }
                    continue;
                }

                complete(run, assistant);
                return;
            }
        } catch (RuntimeException ex) {
            if (run.interruptRequested()) {
                markInterrupted(run);
            } else {
                fail(run, ex.getMessage());
            }
        }
    }

    private StreamResult stream(RunState run, Prompt prompt) {
        Sinks.Empty<Void> signal = Sinks.empty();
        run.interruptSignal(signal);

        AtomicReference<ChatResponse> lastChunk = new AtomicReference<>();
        AtomicReference<ChatResponse> aggregated = new AtomicReference<>();
        AssistantDraft draft = new AssistantDraft();
        run.currentMessageId(draft.id());

        Flux<ChatResponse> flux = new MessageAggregator()
            .aggregate(chatModel.stream(prompt), aggregated::set);

        try {
            flux.takeUntilOther(signal.asMono())
                .doOnNext(chunk -> {
                    lastChunk.set(chunk);
                    draft.update(chunk);
                    run.currentText(draft.text());
                    run.currentReasoning(draft.reasoning());
                    run.publish("assistant_message", Map.of(
                        "message", MessagePayloads.message(
                            draft.id(), draft.text(), draft.reasoning(),
                            List.of(), Map.of(), "running", null)));
                })
                .blockLast();
        } catch (RuntimeException ex) {
            if (!run.interruptRequested()) {
                throw ex;
            }
        } finally {
            if (run.interruptSignal() == signal) {
                run.interruptSignal(null);
            }
        }

        if (run.interruptRequested()) {
            return null;
        }
        ChatResponse response = aggregated.get() != null ? aggregated.get() : lastChunk.get();
        return new StreamResult(response, lastChunk.get(), draft);
    }

    private void pause(
        RunState run,
        Prompt prompt,
        ChatResponse response,
        AssistantMessage assistant,
        List<String> awaiting
    ) {
        PauseReason reason = assistant.getToolCalls().stream()
            .anyMatch(call -> HUMAN_TOOLS.contains(call.name()))
            ? PauseReason.TOOL_INPUT
            : PauseReason.TOOL_CONFIRMATION;

        run.paused(new PausedState(prompt, response, assistant.getToolCalls(), awaiting, reason));
        run.status(RunStatus.WAITING_TOOL);
        run.decisions().clear();
        run.inputs().clear();

        run.publish("assistant_message", Map.of(
            "message", MessagePayloads.message(
                assistant, Map.of(), "requires-action", "tool-calls")));

        Map<String, Object> paused = new LinkedHashMap<>();
        paused.put("reason", reason == PauseReason.TOOL_INPUT ? "tool_input" : "tool_confirmation");
        paused.put("awaiting", awaiting);
        paused.put("toolCalls", MessagePayloads.toolCalls(assistant.getToolCalls()));
        run.publish("run_paused", paused);
    }

    private void executeTools(RunState run, Prompt prompt, ChatResponse response) {
        ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
        applyToolResult(run, result);

        if (result.returnDirect()) {
            AssistantMessage direct = directAnswer(result);
            sessionService.appendMessage(run.sessionId(), direct);
            complete(run, direct);
        }
    }

    private void resumeConfirmation(RunState run, PausedState paused, List<ToolCallDecision> decisions) {
        try {
            ToolExecutionResult result = toolCallingManager.executeToolCalls(
                paused.prompt(), paused.response(), new ToolCallDecisions(decisions));
            applyToolResult(run, result);
            run.publish("run_resumed", Map.of("runId", run.runId()));
            if (result.returnDirect()) {
                AssistantMessage direct = directAnswer(result);
                sessionService.appendMessage(run.sessionId(), direct);
                complete(run, direct);
                return;
            }
            runLoop(run);
        } catch (RuntimeException ex) {
            fail(run, ex.getMessage());
        }
    }

    private void resumeInput(RunState run, PausedState paused) {
        try {
            List<ToolResponseMessage.ToolResponse> responses = paused.toolCalls().stream()
                .map(call -> new ToolResponseMessage.ToolResponse(
                    call.id(), call.name(),
                    run.inputs().getOrDefault(call.id(), "")))
                .toList();
            ToolResponseMessage message = ToolResponseMessage.builder()
                .responses(responses)
                .build();
            sessionService.appendMessage(run.sessionId(), message);
            publishToolResults(run, message);
            run.publish("run_resumed", Map.of("runId", run.runId()));
            runLoop(run);
        } catch (RuntimeException ex) {
            fail(run, ex.getMessage());
        }
    }

    private void applyToolResult(RunState run, ToolExecutionResult result) {
        ToolResponseMessage response = lastToolResponse(result.conversationHistory());
        if (response != null) {
            sessionService.appendMessage(run.sessionId(), response);
            publishToolResults(run, response);
        }
    }

    private void publishToolResults(RunState run, ToolResponseMessage message) {
        for (ToolResponseMessage.ToolResponse response : message.getResponses()) {
            run.publish("tool_result", MessagePayloads.toolResult(
                response.id(), response.responseData(), false));
        }
    }

    private void complete(RunState run, AssistantMessage assistant) {
        run.status(RunStatus.COMPLETED);
        run.paused(null);
        run.decisions().clear();
        run.inputs().clear();

        Map<String, Object> message = MessagePayloads.message(
            assistant, Map.of(), "complete", "stop");
        run.publish("assistant_message", Map.of("message", message));

        Map<String, Object> completed = new LinkedHashMap<>();
        completed.put("runId", run.runId());
        completed.put("message", message);
        run.publish("run_completed", completed);
    }

    private void markInterrupted(RunState run) {
        synchronized (run.lock()) {
            if (run.status() == RunStatus.COMPLETED
                || run.status() == RunStatus.INTERRUPTED
                || run.status() == RunStatus.FAILED) {
                return;
            }

            PausedState paused = run.paused();
            Map<String, Object> message;
            if (paused != null) {
                ensureNoOpenToolCalls(run.sessionId());
                AssistantMessage assistant = paused.response() != null
                    && paused.response().getResult() != null
                    ? paused.response().getResult().getOutput()
                    : null;
                message = assistant != null
                    ? MessagePayloads.message(assistant, Map.of(), "incomplete", "cancelled")
                    : MessagePayloads.message(
                        run.currentMessageId(), run.currentText(), run.currentReasoning(),
                        List.of(), Map.of(), "incomplete", "cancelled");
                run.paused(null);
            } else {
                message = MessagePayloads.message(
                    run.currentMessageId(), run.currentText(), run.currentReasoning(),
                    List.of(), Map.of(), "incomplete", "cancelled");
            }

            run.status(RunStatus.INTERRUPTED);
            run.decisions().clear();
            run.inputs().clear();
            run.publish("assistant_message", Map.of("message", message));

            Map<String, Object> interrupted = new LinkedHashMap<>();
            interrupted.put("runId", run.runId());
            interrupted.put("reason", run.interruptReason());
            interrupted.put("message", message);
            run.publish("run_interrupted", interrupted);
        }
    }

    private void fail(RunState run, String error) {
        synchronized (run.lock()) {
            if (run.status() == RunStatus.COMPLETED
                || run.status() == RunStatus.INTERRUPTED
                || run.status() == RunStatus.FAILED) {
                return;
            }
            run.status(RunStatus.FAILED);
            run.paused(null);
            run.decisions().clear();
            run.inputs().clear();
            Map<String, Object> failed = new LinkedHashMap<>();
            failed.put("runId", run.runId());
            failed.put("error", error == null ? "unknown" : error);
            run.publish("run_failed", failed);
        }
    }

    private void ensureNoOpenToolCalls(String sessionId) {
        List<Message> messages = sessionService.getActiveMessages(sessionId);
        if (messages.isEmpty()) {
            return;
        }
        Message last = messages.get(messages.size() - 1);
        if (!(last instanceof AssistantMessage assistant) || !assistant.hasToolCalls()) {
            return;
        }
        List<ToolResponseMessage.ToolResponse> responses = assistant.getToolCalls().stream()
            .map(call -> new ToolResponseMessage.ToolResponse(
                call.id(), call.name(), "No result was recorded for this tool call."))
            .toList();
        ToolResponseMessage message = ToolResponseMessage.builder()
            .responses(responses)
            .build();
        sessionService.appendMessage(sessionId, message);
    }

    private Prompt buildPrompt(String sessionId) {
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(SYSTEM_PROMPT));
        messages.addAll(sessionService.getActiveMessages(sessionId));
        return new Prompt(messages, toolOptions);
    }

    private ToolResponseMessage lastToolResponse(List<Message> history) {
        for (int i = history.size() - 1; i >= 0; i--) {
            if (history.get(i) instanceof ToolResponseMessage response) {
                return response;
            }
        }
        return null;
    }

    private AssistantMessage directAnswer(ToolExecutionResult result) {
        ToolResponseMessage response = lastToolResponse(result.conversationHistory());
        String text = response == null
            ? "工具已执行"
            : response.getResponses().stream()
                .map(ToolResponseMessage.ToolResponse::responseData)
                .reduce((a, b) -> a + "\n" + b)
                .orElse("工具已执行");
        return AssistantMessage.builder().content(text).build();
    }

    private RunState requireRun(String runId) {
        RunState run = runs.get(runId);
        if (run == null) {
            throw new IllegalArgumentException("run 不存在: " + runId);
        }
        return run;
    }

    private PausedState requirePaused(RunState run, PauseReason reason) {
        PausedState paused = run.paused();
        if (run.status() != RunStatus.WAITING_TOOL || paused == null) {
            throw new IllegalStateException("run 当前没有暂停: " + run.runId());
        }
        if (paused.reason() != reason) {
            throw new IllegalStateException("run 暂停原因不匹配: " + paused.reason());
        }
        return paused;
    }

    private static void requireAwaiting(PausedState paused, String toolCallId) {
        if (!paused.awaiting().contains(toolCallId)) {
            throw new IllegalArgumentException("toolCallId 不在等待列表: " + toolCallId);
        }
    }

    private static boolean allDecided(RunState run, PausedState paused) {
        return paused.awaiting().stream().allMatch(run.decisions()::containsKey);
    }

    private static boolean allInput(RunState run, PausedState paused) {
        return paused.awaiting().stream().allMatch(run.inputs()::containsKey);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }

    private record StreamResult(
        ChatResponse response,
        ChatResponse lastChunk,
        AssistantDraft draft
    ) {
    }
}
