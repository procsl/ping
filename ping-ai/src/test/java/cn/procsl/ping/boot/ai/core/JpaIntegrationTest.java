package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;
import cn.procsl.ping.boot.ai.stream.StreamEvent;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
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
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = {AgentApplication.class, JpaIntegrationTest.Config.class},
    properties = {
        "spring.datasource.url=jdbc:h2:mem:agent-jpa-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
@DisplayName("Agent JPA 持久化集成")
class JpaIntegrationTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(10);

    @Autowired
    private SessionManager agent;

    @Autowired
    private org.springframework.ai.session.SessionRepository sessionRepository;

    @Autowired
    private SessionService sessions;

    @Autowired
    private TurnService turns;

    @Autowired
    private ScriptedChatModel model;

    @BeforeEach
    void reset() {
        model.reset();
    }

    @Test
    @DisplayName("JPA 会话日志持久化回合、工具审批与恢复")
    void persistsTurnAndToolEventsThroughJpa() {
        sessions.create(CreateSessionRequest.builder()
            .id("100")
            .metadata(Map.of("agent", "true"))
            .build());
        model.then(toolCall("call-1", "shell", "{\"command\":\"true\",\"description\":\"test\"}"));
        model.then(text("时间已获取"));

        List<StreamEvent> paused = agent.send("100", SessionManager.SendCommand.direct("现在几点"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(paused);
        assertEquals(2, paused.size());
        assertEquals("llm.tool_call", paused.get(0).type());
        assertEquals("llm.approval_required", paused.get(1).type());
        assertEquals(StopReason.REQUIRES_ACTION, turns.status("100").stopReason());
        tools.jackson.databind.json.JsonMapper json = tools.jackson.databind.json.JsonMapper.builder()
            .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE)
            .build();
        assertEquals(json.convertValue(agent.get("100", SessionManager.Projection.RUNTIME).pendingApproval(), Map.class),
            paused.get(1).payload());
        String questionId = (String) paused.get(1).payload().get("question_id");
        assertNotNull(questionId);

        List<StreamEvent> resumed = agent.send("100", SessionManager.SendCommand.approve(questionId, List.of(new ToolDecision("call-1", true, null))))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(resumed);
        assertEquals(3, resumed.size());
        assertEquals("llm.tool_result", resumed.get(0).type());
        assertEquals("llm.text.delta", resumed.get(1).type());
        assertEquals("llm.done", resumed.get(2).type());
        assertEquals(StopReason.END_TURN, turns.status("100").stopReason());
        List<Message> messages = sessions.getActiveMessages("100");
        assertTrue(messages.stream().anyMatch(message -> message.getMessageType() == MessageType.TOOL));
        assertTrue(sessions.getEvents("100", EventFilter.all()).stream()
            .anyMatch(event -> event.getType().toString().startsWith("TURN.")));
    }

    @Test
    @DisplayName("appendEvents 版本过期且候选事件重复时返回 false 而不抛异常")
    void staleAppendEventsReturnsFalseBeforeDuplicateCheck() {
        sessions.create(CreateSessionRequest.builder()
            .id("append-cas").metadata(Map.of("agent", "true")).build());
        var event = org.springframework.ai.session.SessionEvent.builder()
            .sessionId("append-cas").message(new UserMessage("重复候选")).build();
        sessionRepository.appendEvent(event);
        long staleVersion = sessionRepository.getEventVersion("append-cas") - 1;
        assertEquals(false, sessionRepository.appendEvents("append-cas", List.of(event, event), staleVersion));
        assertEquals(true, sessionRepository.appendEvents("append-cas", List.of(
            org.springframework.ai.session.SessionEvent.builder()
                .sessionId("append-cas").message(new UserMessage("a")).build(),
            org.springframework.ai.session.SessionEvent.builder()
                .sessionId("append-cas").message(new UserMessage("b")).build()), staleVersion + 1));
    }

    @Test
    @DisplayName("分支继承模型覆盖配置，回滚保留原创建与过期时间")
    void branchInheritsModelConfigAndRewindKeepsTimestamps() {
        var source = agent.create(new SessionManager.CreateCommand("源会话", null, null, 12L, "custom-model", "high", null, null, null, null));
        String sourceId = source.id();
        model.then(text("答一"));
        model.then(text("答二"));
        agent.send(sourceId, SessionManager.SendCommand.direct("问一")).collectList().block(TIMEOUT);
        agent.send(sourceId, SessionManager.SendCommand.direct("问二")).collectList().block(TIMEOUT);

        var original = agent.get(sourceId, SessionManager.Projection.FULL);
        var branch = agent.create(SessionManager.CreateCommand.fork(sourceId, 1));
        SessionManager.SessionView branchConfig = agent.get(branch.id(), SessionManager.Projection.FULL);
        assertEquals(12L, branchConfig.modelId());
        assertEquals("custom-model", branchConfig.modelName());
        assertEquals("high", branchConfig.reasoningEffort());

        agent.update(sourceId, SessionManager.UpdateCommand.rewind(1));
        var rewound = agent.get(sourceId, SessionManager.Projection.FULL);
        assertEquals(original.createdAt(), rewound.createdAt());
        assertEquals(original.expiresAt(), rewound.expiresAt());
        assertEquals(2, agent.messages(sourceId, SessionManager.MessageScope.HISTORY).size());
        assertEquals(12L, agent.get(sourceId, SessionManager.Projection.FULL).modelId());
    }

    @Test
    @DisplayName("JPA 持久化部分回复中断标记并支持元数据分页")
    void persistsPartialReplyAndPaginatesSessions() {
        sessions.create(CreateSessionRequest.builder()
            .id("300")
            .metadata(Map.of("agent", "true", "title", "分页一"))
            .build());
        sessions.create(CreateSessionRequest.builder()
            .id("301")
            .metadata(Map.of("agent", "true", "title", "分页二"))
            .build());
        model.then(Flux.concat(Flux.just(text("部分回复")),
            Flux.error(new IllegalStateException("模型失败"))));

        List<StreamEvent> events = agent.send("300", SessionManager.SendCommand.direct("开始"))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(events);
        assertEquals("llm.error", events.get(events.size() - 1).type());
        Message partial = sessions.getActiveMessages("300").stream()
            .filter(message -> message.getMessageType() == MessageType.ASSISTANT
                && "部分回复".equals(message.getText()))
            .findFirst()
            .orElseThrow();
        assertEquals(true, partial.getMetadata().get(cn.procsl.ping.boot.ai.common.SessionMetadata.INTERRUPTED));

        var page = agent.list(1, 1);
        assertTrue(page.total() >= 2);
        assertEquals(1, page.items().size());
        assertEquals("301", page.items().get(0).id());
    }

    @Test
    @DisplayName("JPA 消息分支与撤销到用户消息")
    void branchesAndRewindsThroughJpa() {
        sessions.create(CreateSessionRequest.builder()
            .id("400")
            .metadata(Map.of("agent", "true", "title", "撤销测试"))
            .build());
        model.then(text("一"));
        model.then(text("二"));
        model.then(text("三"));
        agent.send("400", SessionManager.SendCommand.direct("问一")).collectList().block(TIMEOUT);
        agent.send("400", SessionManager.SendCommand.direct("问二")).collectList().block(TIMEOUT);
        assertEquals(4, agent.messages("400", SessionManager.MessageScope.HISTORY).size());

        var branch = agent.create(SessionManager.CreateCommand.fork("400", 1));
        assertEquals("撤销测试 · 分支",
            agent.get(branch.id(), SessionManager.Projection.FULL).title());
        assertEquals(3, agent.messages(branch.id(), SessionManager.MessageScope.HISTORY).size());

        agent.update("400", SessionManager.UpdateCommand.rewind(1));
        assertEquals(2, agent.messages("400", SessionManager.MessageScope.HISTORY).size());
        assertEquals("撤销测试",
            agent.get("400", SessionManager.Projection.FULL).title());

        agent.send("400", SessionManager.SendCommand.direct("问三")).collectList().block(TIMEOUT);
        assertEquals(4, agent.messages("400", SessionManager.MessageScope.HISTORY).size());
        assertEquals("三", agent.messages("400", SessionManager.MessageScope.HISTORY).get(3).text());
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
