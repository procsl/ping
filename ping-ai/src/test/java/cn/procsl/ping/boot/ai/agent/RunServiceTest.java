package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.core.tool.AddTool;
import cn.procsl.ping.boot.ai.core.tool.AskUserTool;
import cn.procsl.ping.boot.ai.core.tool.BookFlightTool;
import cn.procsl.ping.boot.ai.core.tool.CurrentTimeTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@DisplayName("RunService 后端运行态")
class RunServiceTest {

    private final ScriptedChatModel chatModel = new ScriptedChatModel();
    private final SessionService sessionService = DefaultSessionService.builder()
        .sessionRepository(InMemorySessionRepository.builder().build())
        .build();
    private final BookFlightTool bookFlightTool = new BookFlightTool();
    private final ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor();

    private final RunService runService = new RunService(
        chatModel,
        sessionService,
        ToolCallingManager.builder()
            .toolCallConfirmationPolicy(ToolCallConfirmationPolicy.fromToolMetadata())
            .build(),
        new CurrentTimeTool(),
        new AddTool(),
        bookFlightTool,
        new AskUserTool(),
        executor
    );

    @AfterEach
    void shutdown() {
        executor.shutdownNow();
    }

    @Test
    @DisplayName("普通文本 run：写入 Session 并产生完整事件")
    void textRunCompletes() {
        chatModel.enqueue(text("你好"));

        String runId = runService.start("s1", "hi", "r1");
        awaitStatus(runId, RunStatus.COMPLETED);

        RunState run = runService.run(runId);
        assertEquals("COMPLETED", run.summary().get("status"));
        assertTrue(run.events().stream().anyMatch(e -> e.type().equals("run_started")));
        assertTrue(run.events().stream().anyMatch(e -> e.type().equals("run_completed")));

        List<Message> messages = sessionService.getActiveMessages("s1");
        assertEquals(2, messages.size());
        assertEquals("你好", messages.get(1).getText());
    }

    @Test
    @DisplayName("确认工具：暂停、允许后执行并恢复")
    void confirmationPausesAndResumes() {
        chatModel.enqueue(toolCall("call-1", "bookFlight",
            "{\"flightNumber\":\"VX205\"}"));
        chatModel.enqueue(text("已预订"));

        String runId = runService.start("s2", "帮我订 VX205", "r2");
        awaitStatus(runId, RunStatus.WAITING_TOOL);

        RunState run = runService.run(runId);
        assertNotNull(run.paused());
        assertEquals(PauseReason.TOOL_CONFIRMATION, run.paused().reason());
        assertTrue(run.events().stream().anyMatch(e -> e.type().equals("run_paused")));

        runService.decide(runId, "call-1", true, null);
        awaitStatus(runId, RunStatus.COMPLETED);

        assertEquals(1, bookFlightTool.bookingCount());
        List<Message> messages = sessionService.getActiveMessages("s2");
        assertTrue(messages.stream().anyMatch(m ->
            m instanceof ToolResponseMessage tr
                && tr.getResponses().stream()
                    .anyMatch(r -> r.responseData().contains("已预订航班"))));
    }

    @Test
    @DisplayName("输入工具：暂停、提交输入后按 ToolResponseMessage 恢复")
    void inputPausesAndResumes() {
        chatModel.enqueue(toolCall("call-2", "askUser",
            "{\"question\":\"靠窗还是过道？\"}"));
        chatModel.enqueue(text("好的"));

        String runId = runService.start("s3", "帮我选座", "r3");
        awaitStatus(runId, RunStatus.WAITING_TOOL);

        RunState run = runService.run(runId);
        assertEquals(PauseReason.TOOL_INPUT, run.paused().reason());

        runService.input(runId, "call-2", "靠窗");
        awaitStatus(runId, RunStatus.COMPLETED);

        List<Message> messages = sessionService.getActiveMessages("s3");
        assertTrue(messages.stream().anyMatch(m ->
            m instanceof ToolResponseMessage tr
                && tr.getResponses().stream()
                    .anyMatch(r -> r.responseData().equals("靠窗"))));
    }

    @Test
    @DisplayName("暂停时显式中断：不执行工具，并补齐中性 tool result")
    void interruptPausedRun() {
        chatModel.enqueue(toolCall("call-3", "bookFlight",
            "{\"flightNumber\":\"VX1\"}"));

        String runId = runService.start("s4", "订 VX1", "r4");
        awaitStatus(runId, RunStatus.WAITING_TOOL);

        runService.interrupt(runId, "user_cancelled");
        awaitStatus(runId, RunStatus.INTERRUPTED);

        assertEquals(0, bookFlightTool.bookingCount());
        RunState run = runService.run(runId);
        assertTrue(run.events().stream().anyMatch(e -> e.type().equals("run_interrupted")));

        List<Message> messages = sessionService.getActiveMessages("s4");
        assertTrue(messages.stream().anyMatch(m ->
            m instanceof ToolResponseMessage tr
                && tr.getResponses().stream()
                    .anyMatch(r -> r.responseData().contains("No result was recorded"))));
    }

    @Test
    @DisplayName("完成后订阅能从 seq=0 回放全部事件")
    void replayAfterCompletion() {
        chatModel.enqueue(text("hello"));

        String runId = runService.start("s5", "hi", "r5");
        awaitStatus(runId, RunStatus.COMPLETED);

        List<RunEvent> replayed = new ArrayList<>();
        runService.subscribe(runId, 0, replayed::add);

        assertFalse(replayed.isEmpty());
        assertTrue(replayed.stream().anyMatch(e -> e.type().equals("run_started")));
        assertTrue(replayed.stream().anyMatch(e -> e.type().equals("run_completed")));
        assertEquals(replayed.size(), replayed.stream().map(RunEvent::seq).distinct().count());
    }


    private void awaitStatus(String runId, RunStatus expected) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            if (runService.run(runId).status() == expected) {
                return;
            }
            try {
                Thread.sleep(20);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                fail("等待被中断");
            }
        }
        fail("等待 run 状态超时: " + expected + "，当前 " + runService.run(runId).status());
    }

    private static ChatResponse text(String text) {
        AssistantMessage message = AssistantMessage.builder().content(text).build();
        return ChatResponse.builder()
            .generations(List.of(new Generation(message,
                ChatGenerationMetadata.builder().finishReason("stop").build())))
            .build();
    }

    private static ChatResponse toolCall(String id, String name, String args) {
        AssistantMessage message = AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, args)))
            .build();
        return ChatResponse.builder()
            .generations(List.of(new Generation(message,
                ChatGenerationMetadata.builder().finishReason("tool_calls").build())))
            .metadata("spring.ai.tool-calls-awaiting-decision", List.of(id))
            .build();
    }

    private static final class ScriptedChatModel implements ChatModel {

        private final Queue<ChatResponse> responses = new ConcurrentLinkedQueue<>();

        void enqueue(ChatResponse... values) {
            responses.addAll(List.of(values));
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            return responses.poll();
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            ChatResponse response = responses.poll();
            return response == null
                ? Flux.error(new IllegalStateException("没有可用的脚本响应"))
                : Flux.just(response);
        }
    }
}
