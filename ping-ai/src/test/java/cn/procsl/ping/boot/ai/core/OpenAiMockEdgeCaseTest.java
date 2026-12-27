package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;

import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("OpenAI 免注册 Mock 极端场景")
class OpenAiMockEdgeCaseTest {
    private SessionRepository repository;


    private static final Duration TIMEOUT = Duration.ofSeconds(20);

    private SessionService sessions;
    private TurnService turns;
    private ToolCallingManager tools;

    @BeforeEach
    void setUp() {
        this.repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder()
            .id("1")
            .metadata(Map.of("agent", "true"))
            .build());
        sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        turns = new TurnService(sessions);
        tools = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) -> true)
            .maxTotalToolCalls(5)
            .build();
    }

    @Test
    @DisplayName("正常回复完成回合")
    void completesNormalChat() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, "Say this is a test");

        assertNotNull(events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.TEXT_DELTA.equals(event.type())),
            () -> "缺少文本事件: " + events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "缺少完成事件: " + events);
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("429 限流映射为错误事件并结束回合")
    void reportsRateLimitError() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, MockLlmProvider.sondahub("[[error:429]]"));

        assertNotNull(events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.ERROR.equals(event.type())),
            () -> "限流未产生错误事件: " + events);
        assertFalse(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "限流不应产生完成事件: " + events);
        assertFalse(turns.status("1").isRunning(), "错误后会话不应卡在运行中");
    }

    @Test
    @DisplayName("503 服务过载映射为错误事件")
    void reportsOverloadError() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, MockLlmProvider.sondahub("[[error:503]]"));

        assertNotNull(events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.ERROR.equals(event.type())),
            () -> "过载未产生错误事件: " + events);
        assertFalse(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "过载不应产生完成事件: " + events);
    }

    @Test
    @DisplayName("流式响应中途断开不得当作正常完成")
    void handlesBrokenStream() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, MockLlmProvider.sondahub("[[break]]"));

        assertNotNull(events);
        assertFalse(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "中断的流不应产生完成事件: " + events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.ERROR.equals(event.type())),
            () -> "中断的流应产生错误事件: " + events);
    }

    @Test
    @DisplayName("慢速流触发客户端超时并结束回合")
    void handlesSlowStreamTimeout() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(
            MockLlmProvider.SONDAHUB.chatModel("gpt-4o", Duration.ofSeconds(2)));

        List<StreamEvent> events = chat(agent, MockLlmProvider.sondahub("[[slow]]"));

        assertNotNull(events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.ERROR.equals(event.type())),
            () -> "超时未产生错误事件: " + events);
        assertFalse(turns.status("1").isRunning(), "超时后会话不应卡在运行中");
    }

    @Test
    @DisplayName("非法 JSON 响应映射为错误事件")
    void handlesMalformedJson() {
        MockLlmProvider.FUNAPI.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.FUNAPI.chatModel("mock-malformed-json", TIMEOUT));

        List<StreamEvent> events = chat(agent, "hello");

        assertNotNull(events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.ERROR.equals(event.type())),
            () -> "非法 JSON 未产生错误事件: " + events);
        assertFalse(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "非法 JSON 不应产生完成事件: " + events);
    }

    @Test
    @DisplayName("工具调用进入审批并可在拒绝后恢复")
    void handlesToolCallApproval() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> paused = chat(agent, MockLlmProvider.sondahub("[[tool]]"));

        assertNotNull(paused);
        assertTrue(paused.stream().anyMatch(event -> EventMapper.TOOL_CALL.equals(event.type())),
            () -> "缺少工具调用事件: " + paused);
        StreamEvent approval = paused.stream()
            .filter(event -> EventMapper.APPROVAL_REQUIRED.equals(event.type()))
            .findFirst()
            .orElse(null);
        assertNotNull(approval, () -> "缺少审批事件: " + paused);
        TurnStatus status = turns.status("1");
        assertTrue(status.isParked(), "工具调用应等待审批");

        String questionId = String.valueOf(approval.payload().get("question_id"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> calls =
            (List<Map<String, Object>>) approval.payload().get("tool_calls");
        assertNotNull(calls);
        assertFalse(calls.isEmpty(), () -> "审批事件缺少工具调用: " + approval);
        List<ToolDecision> decisions = calls.stream()
            .map(call -> new ToolDecision(
                String.valueOf(call.get("key")), false, "用户拒绝"))
            .toList();
        List<StreamEvent> resumed = agent.send("1", SessionManager.SendCommand.approve(questionId, decisions))
            .collectList()
            .block(TIMEOUT);

        assertNotNull(resumed);
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("模型拒答不产生文本且正常结束回合")
    void handlesRefusal() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, MockLlmProvider.sondahub("[[refuse]]"));

        assertNotNull(events);
        assertFalse(events.stream().anyMatch(event -> EventMapper.TEXT_DELTA.equals(event.type())),
            () -> "拒答不应输出正文: " + events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "拒答应正常结束回合: " + events);
    }

    @Test
    @DisplayName("达到输出上限的截断响应正常结束回合")
    void handlesTruncatedResponse() {
        MockLlmProvider.FUNAPI.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.FUNAPI.chatModel("mock-length", TIMEOUT));

        List<StreamEvent> events = chat(agent, "hello");

        assertNotNull(events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "截断响应应正常结束回合: " + events);
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
    }

    @Test
    @DisplayName("请求头注入的 500 错误映射为错误事件")
    void handlesHeaderInducedError() {
        MockLlmProvider.LLM_MOCK.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.LLM_MOCK.chatModel("gpt-4o", TIMEOUT,
            Map.of("x-llm-mock-status", "500")));

        List<StreamEvent> events = chat(agent, "hello");

        assertNotNull(events);
        assertTrue(events.stream().anyMatch(event -> EventMapper.ERROR.equals(event.type())),
            () -> "注入的 500 未产生错误事件: " + events);
        assertFalse(events.stream().anyMatch(event -> EventMapper.DONE.equals(event.type())),
            () -> "注入的 500 不应产生完成事件: " + events);
    }

    private SessionManager agent(org.springframework.ai.chat.model.ChatModel model) {
        return TestSessionManagers.create(model, sessions, repository, turns, tools, List.of(TestToolProvider.provider()));
    }

    private List<StreamEvent> chat(SessionManager agent, String text) {
        return agent.send("1", SessionManager.SendCommand.direct(text)).collectList().block(TIMEOUT);
    }
}
