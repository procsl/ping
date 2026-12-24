package cn.procsl.ping.boot.ai.channel;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("通道主动请求（不依赖 WebSocket）")
class RequesterTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @DisplayName("request 阻塞等待 response")
    void requestAndResponseWithoutWebSocket() {
        Map<String, Object> sent = new LinkedHashMap<>();
        WebSocketHandler.SessionRequester[] holder = new WebSocketHandler.SessionRequester[1];

        // 假通道：写出 request 后立刻注入一个 response，模拟对端处理。
        holder[0] = new WebSocketHandler.SessionRequester(frame -> {
            sent.putAll(frame);
            String responseId = String.valueOf(frame.get("request_id"));
            holder[0].acceptResponse(JSON.readTree("""
                {
                  "frame_type": "response",
                  "response_id": "%s",
                  "path": "/client/ping",
                  "headers": {"status_code": 200, "is_final": true},
                  "body": {"message": "pong"}
                }
                """.formatted(responseId)));
        }, JSON);

        JsonNode body = holder[0].request("GET", "/client/ping", Map.of());

        assertEquals("request", sent.get("frame_type"));
        assertEquals("GET", sent.get("method"));
        assertEquals("pong", body.path("message").asString());
    }

    @Test
    @DisplayName("错误响应直接抛异常")
    void errorResponseThrows() {
        WebSocketHandler.SessionRequester[] holder = new WebSocketHandler.SessionRequester[1];
        holder[0] = new WebSocketHandler.SessionRequester(frame -> {
            String responseId = String.valueOf(frame.get("request_id"));
            holder[0].acceptResponse(JSON.readTree("""
                {
                  "frame_type": "response",
                  "response_id": "%s",
                  "path": "/client/error",
                  "headers": {"status_code": 500, "is_final": true},
                  "body": {"error_message": "boom"}
                }
                """.formatted(responseId)));
        }, JSON);

        Requester.RequestException error = assertThrows(
            Requester.RequestException.class,
            () -> holder[0].request("GET", "/client/error", Map.of()));
        assertEquals(500, error.statusCode());
        assertEquals("boom", error.getMessage());
    }

    @Test
    @DisplayName("没有 response 时按超时失败")
    void timeoutThrows() {
        WebSocketHandler.SessionRequester requester = new WebSocketHandler.SessionRequester(frame -> {
            // 不响应
        }, JSON);

        Requester.RequestException error = assertThrows(
            Requester.RequestException.class,
            () -> requester.request("GET", "/client/timeout", Map.of(),
                Map.of(), Duration.ofMillis(10)));
        assertEquals(504, error.statusCode());
        assertTrue(error.getMessage().contains("超时"));
    }

    @Test
    @DisplayName("连接关闭时唤醒等待者")
    void closeWakesUpWaiter() {
        WebSocketHandler.SessionRequester[] holder = new WebSocketHandler.SessionRequester[1];
        holder[0] = new WebSocketHandler.SessionRequester(frame ->
            Thread.ofVirtual().start(() -> holder[0].close("连接已关闭")), JSON);

        Requester.RequestException error = assertThrows(
            Requester.RequestException.class,
            () -> holder[0].request("GET", "/client/close", Map.of(),
                Map.of(), Duration.ofSeconds(5)));
        assertEquals(500, error.statusCode());
        assertTrue(error.getMessage().contains("连接已关闭"));
    }
}
