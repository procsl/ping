package cn.procsl.ping.boot.ai.core;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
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
import org.springframework.ai.session.SessionService;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@DisplayName("Agent 主流程")
class AgentServiceTest {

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
        AgentSessionService agent = agent(model);

        List<AgentEvent> chunks = agent.chat("1", "在吗", approveAll())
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
    @DisplayName("工具审批通过后执行工具并续写回复")
    void runsApprovedTool() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "getCurrentTime", "{}"));
        model.then(text("时间已获取"));
        AgentSessionService agent = agent(model);
        List<String> confirmed = new CopyOnWriteArrayList<>();

        List<AgentEvent> chunks = agent.chat("1", "现在几点",
                (toolCallId, name, arguments) -> {
                    confirmed.add(toolCallId + ":" + name);
                    return new AgentSessionService.ToolDecision(toolCallId, true, null);
                })
            .collectList()
            .block(TIMEOUT);

        assertNotNull(chunks);
        assertEquals(4, chunks.size());
        assertEquals("llm.tool_call", chunks.get(0).type());
        assertEquals("llm.tool_result", chunks.get(1).type());
        assertEquals("llm.text.delta", chunks.get(2).type());
        assertEquals("llm.done", chunks.get(3).type());
        assertEquals(List.of("call-1:getCurrentTime"), confirmed);
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
        List<Message> messages = sessions.getActiveMessages("1");
        assertTrue(messages.stream().anyMatch(message -> message.getMessageType() == MessageType.TOOL));
        assertEquals("时间已获取", messages.get(messages.size() - 1).getText());
    }

    @Test
    @DisplayName("工具审批拒绝时把原因写回模型")
    void deniesTool() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "getCurrentTime", "{}"));
        model.then(text("已取消"));
        AgentSessionService agent = agent(model);

        List<AgentEvent> events = agent.chat("1", "现在几点",
                (toolCallId, name, arguments) ->
                    new AgentSessionService.ToolDecision(toolCallId, false, "用户拒绝"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(events);
        assertEquals("llm.tool_result", events.get(1).type());
        assertEquals("用户拒绝", events.get(1).payload().get("result"));
        List<Message> messages = sessions.getActiveMessages("1");
        ToolResponseMessage response = (ToolResponseMessage) messages.stream()
            .filter(message -> message.getMessageType() == MessageType.TOOL)
            .findFirst()
            .orElseThrow();
        assertEquals("用户拒绝", response.getResponses().get(0).responseData());
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("运行中再次发送返回错误事件，取消后可继续发送")
    void rejectsConcurrentSendAndAllowsAfterCancel() throws Exception {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(Flux.concat(Flux.just(text("第一段")), Flux.never()));
        model.then(text("第二次"));
        AgentSessionService agent = agent(model);

        agent.chat("1", "开始", approveAll()).subscribe();
        awaitStatus(status -> status.isRunning());

        List<AgentEvent> conflict = agent.chat("1", "并发", approveAll())
            .collectList()
            .block(TIMEOUT);
        assertNotNull(conflict);
        assertEquals(1, conflict.size());
        assertEquals("llm.error", conflict.get(0).type());
        assertTrue(turns.status("1").isRunning());

        agent.cancel("1");
        awaitStatus(status -> !status.isRunning());
        assertEquals(StopReason.STOPPED, turns.status("1").stopReason());

        List<AgentEvent> chunks = agent.chat("1", "继续", approveAll())
            .collectList()
            .block(TIMEOUT);
        assertNotNull(chunks);
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("空闲会话取消不改变消息历史")
    void keepsIdleStateOnCancel() {
        ScriptedChatModel model = new ScriptedChatModel();
        AgentSessionService agent = agent(model);

        assertFalse(turns.status("1").isRunning());
        agent.cancel("1");
        assertFalse(turns.status("1").isRunning());
        assertTrue(sessions.getActiveMessages("1").isEmpty());
    }

    @Test
    @DisplayName("模型异常时返回错误事件并标记回合失败")
    void reportsModelError() {
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(Flux.error(new IllegalStateException("模型失败")));
        AgentSessionService agent = agent(model);

        List<AgentEvent> events = agent.chat("1", "在吗", approveAll())
            .collectList()
            .block(TIMEOUT);

        assertNotNull(events);
        assertEquals(1, events.size());
        assertEquals("llm.error", events.get(0).type());
        assertEquals("模型失败", events.get(0).payload().get("message"));
        assertEquals(StopReason.ERROR, turns.status("1").stopReason());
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

    private AgentSessionService agent(ChatModel model) {
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) -> true)
            .maxTotalToolCalls(5)
            .build();
        return new AgentService(model, sessions, turns, manager, List.of());
    }

    private static AgentSessionService.ToolConfirmation approveAll() {
        return (toolCallId, name, arguments) ->
            new AgentSessionService.ToolDecision(toolCallId, true, null);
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
