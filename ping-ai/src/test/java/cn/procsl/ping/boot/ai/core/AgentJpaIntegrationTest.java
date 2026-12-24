package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = {AgentApplication.class, AgentJpaIntegrationTest.Config.class},
    properties = {
        "spring.datasource.url=jdbc:h2:mem:agent-jpa-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("Agent JPA 持久化集成")
class AgentJpaIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private AgentSessionService agent;

    @Autowired
    private SessionService sessions;

    @Autowired
    private TurnService turns;

    @Autowired
    private AgentRecovery recovery;

    @Autowired
    private ScriptedChatModel model;

    @BeforeEach
    void reset() {
        model.reset();
    }

    @Test
    @DisplayName("JPA 会话日志持久化回合、工具调用与结果")
    void persistsTurnAndToolEventsThroughJpa() {
        sessions.create(CreateSessionRequest.builder()
            .id("100")
            .metadata(Map.of("agent", "true"))
            .build());
        model.then(toolCall("call-1", "getCurrentTime", "{}"));
        model.then(text("时间已获取"));

        List<AgentEvent> events = agent.chat("100", "现在几点",
                (toolCallId, name, arguments) ->
                    new AgentSessionService.ToolDecision(toolCallId, true, null))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(events);
        assertEquals(4, events.size());
        assertEquals("llm.tool_call", events.get(0).type());
        assertEquals("llm.tool_result", events.get(1).type());
        assertEquals("llm.text.delta", events.get(2).type());
        assertEquals("llm.done", events.get(3).type());
        assertEquals(StopReason.END_TURN, turns.status("100").stopReason());
        List<Message> messages = sessions.getActiveMessages("100");
        assertTrue(messages.stream().anyMatch(message -> message.getMessageType() == MessageType.TOOL));
        assertTrue(sessions.getEvents("100", EventFilter.all()).stream()
            .anyMatch(event -> event.getType().toString().startsWith("TURN.")));
    }

    @Test
    @DisplayName("启动恢复中断 JPA 中遗留的运行中回合")
    void recoveryStopsOrphanRunningTurn() {
        sessions.create(CreateSessionRequest.builder()
            .id("200")
            .metadata(Map.of("agent", "true"))
            .build());
        turns.start("200", "run-old");
        assertTrue(turns.status("200").isRunning());

        assertTrue(recovery.recover() >= 1);
        assertFalse(turns.status("200").isRunning());
        assertEquals(StopReason.STOPPED, turns.status("200").stopReason());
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

    @TestConfiguration
    static class Config {

        @Bean
        @Primary
        ScriptedChatModel scriptedChatModel() {
            return new ScriptedChatModel();
        }
    }

    static final class ScriptedChatModel implements ChatModel {

        private final Deque<Flux<ChatResponse>> streams = new ArrayDeque<>();

        void reset() {
            streams.clear();
        }

        void then(ChatResponse... responses) {
            streams.add(Flux.just(responses));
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
