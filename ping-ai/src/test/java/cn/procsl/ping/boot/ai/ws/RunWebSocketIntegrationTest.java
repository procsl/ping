package cn.procsl.ping.boot.ai.ws;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.core.tool.BookFlightTool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@SpringBootTest(
    classes = {AgentApplication.class, RunWebSocketIntegrationTest.StubModelConfig.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
@DisplayName("Agent WebSocket 端到端")
class RunWebSocketIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private StubChatModel chatModel;

    @Autowired
    private BookFlightTool bookFlightTool;

    @Test
    @DisplayName("send -> run_paused -> tool_decision -> run_completed")
    void pauseAndResumeOverWebSocket() throws Exception {
        chatModel.enqueue(toolCall("call-ws-1", "bookFlight",
            "{\"flightNumber\":\"VX205\"}"));
        chatModel.enqueue(text("已预订"));

        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = new StandardWebSocketClient()
            .execute(handler, "ws://localhost:" + port + "/v1/ai/ws")
            .get(5, TimeUnit.SECONDS);

        try {
            session.sendMessage(new TextMessage(
                "{\"type\":\"send\",\"sessionId\":\"ws-s1\",\"requestId\":\"ws-r1\",\"text\":\"订 VX205\"}"));

            JsonNode paused = awaitEvent(handler, "run_paused");
            String runId = paused.path("runId").asString();
            String toolCallId = paused.path("data").path("awaiting").path(0).asString();
            assertEquals("tool_confirmation", paused.path("data").path("reason").asString());

            session.sendMessage(new TextMessage(JSON.writeValueAsString(java.util.Map.of(
                "type", "tool_decision",
                "runId", runId,
                "toolCallId", toolCallId,
                "allowed", true
            ))));

            JsonNode completed = awaitEvent(handler, "run_completed");
            assertNotNull(completed.path("data").path("message"));
            assertEquals(1, bookFlightTool.bookingCount());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("ping -> pong")
    void pingPong() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = new StandardWebSocketClient()
            .execute(handler, "ws://localhost:" + port + "/v1/ai/ws")
            .get(5, TimeUnit.SECONDS);
        try {
            session.sendMessage(new TextMessage("{\"type\":\"ping\"}"));
            JsonNode pong = awaitEvent(handler, "pong");
            assertEquals("pong", pong.path("type").asString());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    private static JsonNode awaitEvent(CollectingHandler handler, String type) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            String payload = handler.messages.poll(200, TimeUnit.MILLISECONDS);
            if (payload == null) {
                continue;
            }
            JsonNode event = JSON.readTree(payload);
            if ("error".equals(event.path("type").asString())) {
                fail("WebSocket 返回错误: " + payload);
            }
            if (type.equals(event.path("type").asString())) {
                return event;
            }
        }
        fail("等待事件超时: " + type);
        return null;
    }

    private static ChatResponse text(String value) {
        AssistantMessage message = AssistantMessage.builder().content(value).build();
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

    static final class CollectingHandler extends TextWebSocketHandler {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            messages.add(message.getPayload());
        }
    }

    @TestConfiguration
    static class StubModelConfig {

        @Bean
        @Primary
        StubChatModel stubChatModel() {
            return new StubChatModel();
        }
    }

    static final class StubChatModel implements ChatModel {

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
