package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.common.ServiceException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnInProgressException;
import org.springaicommunity.session.turn.TurnNoLongerRunsException;
import org.springaicommunity.session.turn.TurnParkedException;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStoppedException;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@DisplayName("Agent 主流程")
class SessionManagerTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    private SessionRepository repository;
    private SessionService sessions;
    private TurnService turns;

    @BeforeEach
    void setUp() {
        repository = InMemorySessionRepository.builder().build();
        sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        turns = new TurnService(sessions);
        repository.save(Session.builder()
            .id("1")
            .metadata(Map.of("agent", "true"))
            .build());
    }

    @Test
    @DisplayName("普通消息流式完成后落库并结束回合")
    void completesMessage() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(text("你好"));
        SessionManager agent = agent(model);

        List<StreamEvent> chunks = agent.send("1", SessionManager.SendCommand.direct("在吗"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(chunks);
        assertEquals(2, chunks.size());
        assertEquals("llm.text.delta", chunks.get(0).type());
        assertEquals("你好", chunks.get(0).payload().get("text"));
        assertEquals("llm.done", chunks.get(1).type());
        TurnStatus status = turns.status("1");
        assertFalse(status.isRunning());
        assertEquals(StopReason.END_TURN, status.stopReason());
        List<Message> messages = sessions.getActiveMessages("1");
        assertEquals(2, messages.size());
        assertEquals("在吗", messages.get(0).getText());
        assertEquals("你好", messages.get(1).getText());
    }

    @Test
    @DisplayName("usage 持久化到会话事件并出现在历史与分支中")
    void persistsUsageInHistory() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(new ChatResponse(
            List.of(new Generation(new AssistantMessage("你好"))),
            ChatResponseMetadata.builder()
                .usage(new DefaultUsage(120, 30, 150))
                .build()));
        model.then(new ChatResponse(
            List.of(new Generation(new AssistantMessage("第二答"))),
            ChatResponseMetadata.builder()
                .usage(new DefaultUsage(200, 50, 250))
                .build()));
        SessionManager agent = agent(model);

        List<StreamEvent> chunks = agent.send("1", SessionManager.SendCommand.direct("在吗"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(chunks);
        assertTrue(chunks.stream().anyMatch(event -> "llm.usage".equals(event.type())));
        SessionManager.UsageView usage = usage(agent.messages("1", SessionManager.MessageScope.HISTORY));
        assertEquals(120, usage.promptTokens().intValue());
        assertEquals(30, usage.completionTokens().intValue());
        assertEquals(150, usage.totalTokens().intValue());

        agent.send("1", SessionManager.SendCommand.direct("第二问")).collectList().block(TIMEOUT);
        var branch = agent.create(SessionManager.CreateCommand.fork("1", 1));
        SessionManager.UsageView branchUsage = usage(agent.messages(branch.id(), SessionManager.MessageScope.HISTORY));
        assertEquals(120, branchUsage.promptTokens().intValue());
        assertEquals(30, branchUsage.completionTokens().intValue());
        assertEquals(150, branchUsage.totalTokens().intValue());
    }

    private static SessionManager.UsageView usage(List<SessionManager.MessageView> history) {
        return history.stream()
            .filter(item -> "usage".equals(item.type()))
            .map(SessionManager.MessageView::usage)
            .findFirst()
            .orElseThrow();
    }

    @Test
    @DisplayName("工具审批暂停后通过 decisions 恢复并执行工具")
    void runsApprovedTool() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "sampleTool", "{}"));
        model.then(text("时间已获取"));
        SessionManager agent = agent(model);

        List<StreamEvent> paused = agent.send("1", SessionManager.SendCommand.direct("现在几点"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(paused);
        assertEquals(2, paused.size());
        assertEquals("llm.tool_call", paused.get(0).type());
        assertEquals("llm.approval_required", paused.get(1).type());
        assertEquals(StopReason.REQUIRES_ACTION, turns.status("1").stopReason());
        String questionId = (String) paused.get(1).payload().get("question_id");
        assertNotNull(questionId);
        var state = agent.get("1", SessionManager.Projection.RUNTIME);
        assertEquals("IDLE", state.status());
        assertEquals("REQUIRES_ACTION", state.stopReason());
        assertNotNull(state.pendingApproval());
        assertEquals(questionId, state.pendingApproval().questionId());
        assertEquals("call-1", state.pendingApproval().toolCalls().get(0).key());

        List<StreamEvent> resumed = agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(new ToolDecision("call-1", true, null))))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(resumed);
        assertEquals(3, resumed.size());
        assertEquals("llm.tool_result", resumed.get(0).type());
        assertEquals("llm.text.delta", resumed.get(1).type());
        assertEquals("llm.done", resumed.get(2).type());
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
        List<Message> messages = sessions.getActiveMessages("1");
        assertTrue(messages.stream().anyMatch(message -> message.getMessageType() == MessageType.TOOL));
        assertEquals("时间已获取", messages.get(messages.size() - 1).getText());
    }

    @Test
    @DisplayName("工具审批拒绝时把原因写回模型")
    void deniesTool() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "sampleTool", "{}"));
        model.then(text("已取消"));
        SessionManager agent = agent(model);

        List<StreamEvent> paused = agent.send("1", SessionManager.SendCommand.direct("现在几点"))
            .collectList()
            .block(TIMEOUT);
        assertNotNull(paused);
        String questionId = (String) paused.get(1).payload().get("question_id");

        List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(new ToolDecision("call-1", false, "用户拒绝"))))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(events);
        assertEquals("llm.tool_result", events.get(0).type());
        assertEquals("用户拒绝", events.get(0).payload().get("result"));
        List<Message> messages = sessions.getActiveMessages("1");
        ToolResponseMessage response = (ToolResponseMessage) messages.stream()
            .filter(message -> message.getMessageType() == MessageType.TOOL)
            .findFirst()
            .orElseThrow();
        assertEquals("用户拒绝", response.getResponses().get(0).responseData());
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("工具仍在阻塞执行时已实时收到 llm.tool_call")
    void emitsToolCallWhileToolStillExecuting() throws Exception {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-auto", "blockTool", "{}"));
        model.then(text("阻塞工具已完成"));
        BlockingTool tool = new BlockingTool();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) -> false)
            .toolExecutionExceptionProcessor(ToolErrors::format)
            .maxTotalToolCalls(5)
            .build();
        SessionManager agent = TestSessionManagers.create(model, sessions, repository, turns, manager, List.of(ToolCallbackProvider.from(ToolCallbacks.from(tool))));

        List<StreamEvent> received = new CopyOnWriteArrayList<>();
        CountDownLatch toolCallReceived = new CountDownLatch(1);
        Disposable subscription = agent.send("1", SessionManager.SendCommand.direct("执行阻塞工具"))
            .doOnNext(event -> {
                received.add(event);
                if ("llm.tool_call".equals(event.type())) {
                    toolCallReceived.countDown();
                }
            })
            .subscribe();

        try {
            assertTrue(tool.started.await(3, TimeUnit.SECONDS), "工具应开始执行");
            assertTrue(toolCallReceived.await(2, TimeUnit.SECONDS),
                "工具尚未放行前就应收到 llm.tool_call");
            assertEquals(1, tool.release.getCount(), "收到 tool_call 时工具应仍在执行");
            tool.release.countDown();
            awaitStatus(status -> status.stopReason() == StopReason.END_TURN);
            int callIndex = indexOfType(received, "llm.tool_call");
            int resultIndex = indexOfType(received, "llm.tool_result");
            assertTrue(callIndex >= 0 && resultIndex > callIndex,
                "事件顺序应为 tool_call 在前、tool_result 在后: " + received);
        } finally {
            tool.release.countDown();
            subscription.dispose();
        }
    }

    private static int indexOfType(List<StreamEvent> events, String type) {
        for (int i = 0; i < events.size(); i++) {
            if (type.equals(events.get(i).type())) {
                return i;
            }
        }
        return -1;
    }

    private static final class BlockingTool {
        private final CountDownLatch started = new CountDownLatch(1);
        private final CountDownLatch release = new CountDownLatch(1);

        @Tool(description = "阻塞直到测试放行的工具")
        public String blockTool() {
            started.countDown();
            try {
                if (!release.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("测试工具放行超时");
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("测试工具被中断");
            }
            return "阻塞完成";
        }
    }

    @Test
    @DisplayName("运行中再次发送返回错误事件，取消后可继续发送")
    void rejectsConcurrentSendAndAllowsAfterCancel() throws Exception {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(Flux.concat(Flux.just(text("第一段")), Flux.never()));
        model.then(text("第二次"));
        SessionManager agent = agent(model);

        java.util.concurrent.CountDownLatch firstChunk = new java.util.concurrent.CountDownLatch(1);
        agent.send("1", SessionManager.SendCommand.direct("开始"))
            .doOnNext(event -> {
                if ("llm.text.delta".equals(event.type())) {
                    firstChunk.countDown();
                }
            })
            .subscribe();
        assertTrue(firstChunk.await(5, java.util.concurrent.TimeUnit.SECONDS));
        awaitStatus(status -> status.isRunning());

        ServiceException conflict = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.direct("并发")));
        assertEquals(409, conflict.getStatusCode());
        assertEquals("AGENT_BUSY", conflict.getCode());
        assertTrue(turns.status("1").isRunning());

        agent.update("1", SessionManager.UpdateCommand.cancelAction());
        awaitStatus(status -> !status.isRunning());
        assertEquals(StopReason.STOPPED, turns.status("1").stopReason());

        List<StreamEvent> chunks = agent.send("1", SessionManager.SendCommand.direct("继续"))
            .collectList()
            .block(TIMEOUT);
        assertNotNull(chunks);
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("空闲会话取消不改变消息历史且不追加回合事件")
    void keepsIdleStateOnCancel() {
        ScriptedChatModel model = new ScriptedChatModel();
        SessionManager agent = agent(model);
        int events = sessions.getEvents("1", EventFilter.all()).size();

        assertFalse(turns.status("1").isRunning());
        agent.update("1", SessionManager.UpdateCommand.cancelAction());
        agent.update("1", SessionManager.UpdateCommand.cancelAction());
        assertFalse(turns.status("1").isRunning());
        assertTrue(sessions.getActiveMessages("1").isEmpty());
        assertEquals(events, sessions.getEvents("1", EventFilter.all()).size());
    }

    @Test
    @DisplayName("工具执行异常返回 is_error=true 的事件")
    void marksToolExecutionError() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "failTool", "{}"));
        model.then(text("工具失败已处理"));
        SessionManager agent = agent(model,
            List.of(ToolCallbackProvider.from(ToolCallbacks.from(new FailingTool()))));

        List<StreamEvent> paused = agent.send("1", SessionManager.SendCommand.direct("调用失败工具"))
            .collectList()
            .block(TIMEOUT);
        assertNotNull(paused);
        String questionId = (String) paused.get(1).payload().get("question_id");

        List<StreamEvent> resumed = agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(new ToolDecision("call-1", true, null))))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(resumed);
        assertEquals("llm.tool_result", resumed.get(0).type());
        assertEquals(true, resumed.get(0).payload().get("is_error"));
        assertEquals("boom", resumed.get(0).payload().get("result"));
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("重启后遗留的运行中会话可以由用户取消")
    void cancelsLeftoverRunningTurn() {
        ScriptedChatModel model = new ScriptedChatModel();
        SessionManager agent = agent(model);
        turns.start("1", null);
        assertEquals("RUNNING", agent.get("1", SessionManager.Projection.RUNTIME).status());

        agent.update("1", SessionManager.UpdateCommand.cancelAction());

        var state = agent.get("1", SessionManager.Projection.RUNTIME);
        assertEquals("IDLE", state.status());
        assertEquals("STOPPED", state.stopReason());
        assertFalse(turns.status("1").isRunning());
    }

    @Test
    @DisplayName("模型异常时返回错误事件并标记回合失败")
    void reportsModelError() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(Flux.error(new IllegalStateException("模型失败")));
        SessionManager agent = agent(model);

        List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.direct("在吗"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(events);
        assertEquals(1, events.size());
        assertEquals("llm.error", events.get(0).type());
        assertEquals("模型失败", events.get(0).payload().get("message"));
        assertEquals(StopReason.ERROR, turns.status("1").stopReason());
        List<SessionManager.MessageView> history = agent.messages("1", SessionManager.MessageScope.HISTORY);
        assertTrue(history.stream().anyMatch(item ->
            "error".equals(item.type()) && "模型失败".equals(item.text())));
    }

    @Test
    @DisplayName("从用户消息创建分支并撤销到该消息")
    void branchesAndRewindsAtUserMessage() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(text("第一轮回答"));
        model.then(text("第二轮回答"));
        model.then(text("重新回答"));
        SessionManager agent = agent(model);

        agent.send("1", SessionManager.SendCommand.direct("第一问")).collectList().block(TIMEOUT);
        agent.send("1", SessionManager.SendCommand.direct("第二问")).collectList().block(TIMEOUT);
        assertEquals(4, agent.messages("1", SessionManager.MessageScope.HISTORY).size());

        var branch = agent.create(SessionManager.CreateCommand.fork("1", 1));
        List<SessionManager.MessageView> branchHistory = agent.messages(branch.id(), SessionManager.MessageScope.HISTORY);
        assertEquals(3, branchHistory.size());
        assertEquals("第一问", branchHistory.get(0).text());
        assertEquals("第一轮回答", branchHistory.get(1).text());
        assertEquals("第二问", branchHistory.get(2).text());
        assertEquals("新会话 · 分支",
            agent.get(branch.id(), SessionManager.Projection.FULL).title());

        agent.update("1", SessionManager.UpdateCommand.rewind(1));
        List<SessionManager.MessageView> rewound = agent.messages("1", SessionManager.MessageScope.HISTORY);
        assertEquals(2, rewound.size());
        assertEquals("第一问", rewound.get(0).text());
        assertEquals("第一轮回答", rewound.get(1).text());

        agent.send("1", SessionManager.SendCommand.direct("重新开始")).collectList().block(TIMEOUT);
        assertEquals(4, agent.messages("1", SessionManager.MessageScope.HISTORY).size());
        assertEquals("重新回答", agent.messages("1", SessionManager.MessageScope.HISTORY).get(3).text());
    }

    @Test
    @DisplayName("等待审批时取消返回审批未决错误")
    void rejectsCancelWhileWaitingApproval() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "sampleTool", "{}"));
        SessionManager agent = agent(model);

        List<StreamEvent> paused = agent.send("1", SessionManager.SendCommand.direct("现在几点"))
            .collectList()
            .block(TIMEOUT);
        assertNotNull(paused);

        ServiceException error = assertThrows(ServiceException.class, () -> agent.update("1", SessionManager.UpdateCommand.cancelAction()));
        assertEquals(409, error.getStatusCode());
        assertEquals("APPROVAL_PENDING", error.getCode());
        assertEquals(StopReason.REQUIRES_ACTION, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("取消运行中流时保存已生成的部分回复")
    void persistsPartialReplyOnCancel() throws Exception {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(Flux.concat(Flux.just(text("部分回复")), Flux.never()));
        SessionManager agent = agent(model);
        java.util.concurrent.CountDownLatch firstChunk = new java.util.concurrent.CountDownLatch(1);

        agent.send("1", SessionManager.SendCommand.direct("开始"))
            .doOnNext(event -> {
                if ("llm.text.delta".equals(event.type())) {
                    firstChunk.countDown();
                }
            })
            .subscribe();
        assertTrue(firstChunk.await(5, java.util.concurrent.TimeUnit.SECONDS));
        awaitStatus(status -> status.isRunning());

        agent.update("1", SessionManager.UpdateCommand.cancelAction());
        awaitStatus(status -> !status.isRunning());

        List<Message> messages = sessions.getActiveMessages("1");
        Message partial = messages.stream().filter(message ->
            message.getMessageType() == MessageType.ASSISTANT
                && "部分回复".equals(message.getText())).findFirst().orElseThrow();
        assertEquals(true, partial.getMetadata().get(cn.procsl.ping.boot.ai.common.SessionMetadata.INTERRUPTED));
    }

    @Test
    @DisplayName("前端订阅取消不中断后端模型请求，后台完成后可重新读取完整历史")
    void survivesSubscriberCancelAndContinuesInBackground() throws Exception {
        Sinks.Many<ChatResponse> modelSink = Sinks.many().unicast().onBackpressureBuffer();
        AtomicBoolean sourceCancelled = new AtomicBoolean();
        Flux<ChatResponse> source = modelSink.asFlux()
            .doOnCancel(() -> sourceCancelled.set(true));
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(source);
        SessionManager agent = agent(model);

        Flux<StreamEvent> turn = agent.send("1", SessionManager.SendCommand.direct("开始"));
        List<StreamEvent> firstSubscriber = new CopyOnWriteArrayList<>();
        Disposable subscription = turn.subscribe(firstEvents -> firstSubscriber.add(firstEvents));

        modelSink.tryEmitNext(text("第一段"));
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (firstSubscriber.isEmpty() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertFalse(firstSubscriber.isEmpty());

        subscription.dispose();
        Thread.sleep(100);
        assertFalse(sourceCancelled.get(), "前端断开订阅不应取消后端模型流");
        assertTrue(turns.status("1").isRunning());

        modelSink.tryEmitNext(text("第二段"));
        modelSink.tryEmitComplete();

        long finishDeadline = System.nanoTime() + TIMEOUT.toNanos();
        while (turns.status("1").isRunning() && System.nanoTime() < finishDeadline) {
            Thread.sleep(20);
        }
        assertFalse(sourceCancelled.get(), "正常完成不应触发模型流取消");
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
        String text = sessions.getActiveMessages("1").stream()
            .filter(message -> message.getMessageType() == MessageType.ASSISTANT)
            .map(Message::getText)
            .collect(java.util.stream.Collectors.joining());
        assertTrue(text.contains("第一段第二段"), () -> "后台完成后历史应包含完整回复: " + text);
        model.then(text("下一轮回复"));
        String nextTurn = agent.send("1", SessionManager.SendCommand.direct("下一轮"))
            .filter(event -> "llm.text.delta".equals(event.type()))
            .map(event -> String.valueOf(event.payload().get("text")))
            .collect(java.util.stream.Collectors.joining())
            .block(TIMEOUT);
        assertEquals("下一轮回复", nextTurn);
    }

    @Test
    @DisplayName("模型异常时保存已生成的部分回复")
    void persistsPartialReplyOnError() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(Flux.concat(Flux.just(text("部分回复")),
            Flux.error(new IllegalStateException("模型失败"))));
        SessionManager agent = agent(model);

        List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.direct("开始"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(events);
        assertEquals("llm.error", events.get(events.size() - 1).type());
        List<Message> messages = sessions.getActiveMessages("1");
        Message partial = messages.stream().filter(message ->
            message.getMessageType() == MessageType.ASSISTANT
                && "部分回复".equals(message.getText())).findFirst().orElseThrow();
        assertEquals(true, partial.getMetadata().get(cn.procsl.ping.boot.ai.common.SessionMetadata.INTERRUPTED));
    }

    @Test
    @DisplayName("流内框架异常统一映射为业务错误")
    void mapsFrameworkStreamErrors() {
        TurnStatus idle = TurnStatus.idle();

        ServiceException busy = SessionManager.toServiceException(
            new RuntimeException("wrapped", new TurnInProgressException("1", "run-1")), "1");
        assertNotNull(busy);
        assertEquals(409, busy.getStatusCode());
        assertEquals("AGENT_BUSY", busy.getCode());

        ServiceException parked = SessionManager.toServiceException(
            new TurnParkedException("1"), "1");
        assertNotNull(parked);
        assertEquals("APPROVAL_PENDING", parked.getCode());

        ServiceException notParked = SessionManager.toServiceException(
            new IllegalStateException("Session '1' is not parked on a question; there is nothing to decide on"), "1");
        assertNotNull(notParked);
        assertEquals(409, notParked.getStatusCode());
        assertEquals("NOT_WAITING_APPROVAL", notParked.getCode());

        ServiceException ended = SessionManager.toServiceException(
            new TurnNoLongerRunsException("1", idle, idle), "1");
        assertNotNull(ended);
        assertEquals("TURN_ENDED", ended.getCode());

        ServiceException stopped = SessionManager.toServiceException(
            new TurnStoppedException("1", idle), "1");
        assertNotNull(stopped);
        assertEquals("TURN_STOPPED", stopped.getCode());

        assertEquals(null, SessionManager.toServiceException(new IllegalStateException("boom"), "1"));
    }

    private void awaitStatus(Predicate<TurnStatus> condition) throws Exception {
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.test(turns.status("1"))) {
                return;
            }
            Thread.sleep(10);
        }
        fail("等待回合状态超时: " + turns.status("1"));
    }

    private SessionManager agent(ChatModel model) {
        return agent(model, List.of(TestToolProvider.provider()));
    }

    private SessionManager agent(ChatModel model, List<ToolCallbackProvider> providers) {
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) -> true)
            .toolExecutionExceptionProcessor(ToolErrors::format)
            .maxTotalToolCalls(5)
            .build();
        return TestSessionManagers.create(model, sessions, repository, turns, manager, providers);
    }

    private static ChatResponse text(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ChatResponse toolCall(String id, String name, String arguments) {
        AssistantMessage message = AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new ToolCall(id, "function", name, arguments)))
            .build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    static final class FailingTool {

        @Tool(description = "总是失败的工具")
        public String failTool() {
            throw new IllegalStateException("boom");
        }
    }

    private static final class ScriptedChatModel implements ChatModel {

        private final Deque<Flux<ChatResponse>> streams = new ArrayDeque<>();

        void then(ChatResponse... responses) {
            streams.add(Flux.just(responses));
        }

        void then(Flux<ChatResponse> stream) {
            streams.add(stream);
        }

        @Override
        public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException("测试模型只支持流式调用");
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            Flux<ChatResponse> stream = streams.poll();
            if (stream == null) {
                throw new IllegalStateException("没有预置的模型响应");
            }
            return stream;
        }
    }
}
