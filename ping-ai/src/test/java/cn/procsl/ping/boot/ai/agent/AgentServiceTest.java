package cn.procsl.ping.boot.ai.agent;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.SessionService;

import java.nio.file.Path;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("最小 Agent")
class AgentServiceTest {

    private static final Path RECORDINGS = Path.of("src/test/resources/llm-replay");

    private LlmReplayServer server;

    @BeforeEach
    void start() throws Exception {
        server = LlmReplayServer.replay(RECORDINGS);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    @Test
    @DisplayName("普通对话保留 content、reasoning、usage、finishReason")
    void chatKeepsAllFields() {
        AgentService agent = AgentTestSupport.agent(server.baseUrl("chat-basic"));

        AgentService.AgentResult result = agent.chat("s-chat", "只回复一个词：ok");

        assertFalse(result.content().isBlank());
        assertFalse(result.reasoning().isBlank());
        assertNotNull(result.usage());
        assertFalse(result.finishReason().isBlank());
        assertTrue(result.toolCalls().isEmpty());
    }

    @Test
    @DisplayName("流式对话输出增量和最终结果")
    void streamEmitsDeltasAndResult() {
        AgentService agent = AgentTestSupport.agent(server.baseUrl("stream-basic"));

        List<AgentService.AgentEvent> events = agent
            .stream("s-stream", "只回复一个词：ok")
            .collectList()
            .block();

        assertNotNull(events);
        String content = events.stream()
            .filter(event -> "content".equals(event.type()))
            .map(AgentService.AgentEvent::content)
            .collect(Collectors.joining());
        assertFalse(content.isBlank());

        AgentService.AgentEvent done = events.get(events.size() - 1);
        assertEquals("done", done.type());
        assertNotNull(done.result());
        assertEquals(content, done.result().content());
        assertFalse(done.result().reasoning().isBlank());
    }

    @Test
    @DisplayName("工具调用执行一次并保留调用信息")
    void toolCall() {
        CurrentTimeTool tool = new CurrentTimeTool();
        AgentService agent = AgentTestSupport.agent(server.baseUrl("tool-call"), tool);

        AgentService.AgentResult result = agent.chat("s-tool",
            "现在几点？必须调用 getCurrentTime 工具，不要直接回答。");

        assertEquals(1, tool.calls());
        assertFalse(result.toolCalls().isEmpty());
        assertEquals("getCurrentTime", result.toolCalls().get(0).name());
        assertFalse(result.content().isBlank());
    }

    @Test
    @DisplayName("拒绝确认时不执行工具，并把拒绝结果回给模型")
    void toolDenied() {
        CurrentTimeTool tool = new CurrentTimeTool();
        AgentService agent = AgentTestSupport.agent(server.baseUrl("tool-denied"), tool);

        AgentService.AgentResult result = agent.chat("s-denied",
            "现在几点？必须调用 getCurrentTime 工具，不要直接回答。",
            (name, arguments) -> false);

        assertEquals(0, tool.calls());
        assertFalse(result.toolCalls().isEmpty());

        List<String> requests = server.receivedRequests("tool-denied");
        assertTrue(requests.size() >= 2);
        assertTrue(requests.get(1).contains("用户拒绝执行工具 getCurrentTime"));
        assertFalse(result.content().isBlank());
    }

    @Test
    @DisplayName("同一会话第二轮请求包含第一轮上下文")
    void sessionContext() {
        AgentService agent = AgentTestSupport.agent(server.baseUrl("session"));

        agent.chat("s-session", "记住数字 42，只回答收到。");
        AgentService.AgentResult second = agent.chat("s-session",
            "我刚才让你记住的数字是多少？只回答数字。");

        assertTrue(second.content().contains("42"));
        List<String> requests = server.receivedRequests("session");
        assertEquals(2, requests.size());
        assertTrue(requests.get(1).contains("42"));
    }

    @Test
    @DisplayName("完整两轮：第一轮工具调用，第二轮带上下文")
    void twoCompleteTurns() {
        SessionService sessions = AgentTestSupport.sessions();
        CurrentTimeTool tool = new CurrentTimeTool();
        AgentService agent = new AgentService(
            AgentTestSupport.model(server.baseUrl("two-turns")), sessions, tool,
            org.springframework.ai.model.tool.ToolCallingManager.builder().build());

        AgentService.AgentResult first = agent.chat("s-two",
            "现在几点？必须调用 getCurrentTime 工具，不要直接回答。");
        AgentService.AgentResult second = agent.chat("s-two",
            "把刚才的时间再报一次，只回答时间。");

        assertEquals(1, tool.calls());
        assertFalse(first.toolCalls().isEmpty());
        assertTrue(first.content().contains("当前时间"));
        assertTrue(second.content().matches(".*\\d{2}:\\d{2}.*"));

        List<Message> history = sessions.getActiveMessages("s-two");
        assertTrue(history.size() >= 4);
        assertEquals(2, history.stream()
            .filter(message -> message instanceof UserMessage)
            .count());
        assertTrue(history.stream()
            .anyMatch(message -> message instanceof AssistantMessage));
        assertTrue(sessions.findByMetadata("agent", "true").stream()
            .anyMatch(session -> session.id().equals("s-two")));

        assertEquals(3, server.receivedRequests("two-turns").size());
        assertTrue(server.receivedRequests("two-turns").get(2)
            .contains("把刚才的时间再报一次"));
    }

    @Test
    @DisplayName("模型错误直接抛出")
    void modelError() {
        AgentService agent = AgentTestSupport.agent(server.baseUrl("error"));

        assertThrows(RuntimeException.class,
            () -> agent.chat("s-error", "触发错误"));
    }
}
