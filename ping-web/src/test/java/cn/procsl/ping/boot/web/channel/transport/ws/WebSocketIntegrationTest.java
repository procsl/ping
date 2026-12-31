package cn.procsl.ping.boot.web.channel.transport.ws;

import cn.procsl.ping.boot.web.TestWebApplication;
import cn.procsl.ping.boot.web.channel.annotation.Mapping;
import cn.procsl.ping.boot.web.channel.dispatch.Exchange;
import cn.procsl.ping.boot.web.channel.outbound.Requester;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = {TestWebApplication.class, WebSocketIntegrationTest.TestChannel.class},
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "spring.jackson.property-naming-strategy=SNAKE_CASE"
)
@DisplayName("通道 WebSocket 适配")
class WebSocketIntegrationTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;

    @Autowired
    private WebSocketHandler channelHandler;

    @Test
    @DisplayName("客户端发 request，服务端反射调用 @Mapping 方法")
    void invokeAnnotatedMethod() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "channel-request-1",
                  "path": "/test/hello",
                  "method": "GET",
                  "headers": {},
                  "body": {}
                }
                """));

            JsonNode response = awaitFrame(handler);
            assertEquals("response", response.path("frame_type").asString());
            assertEquals("channel-request-1", response.path("response_id").asString());
            assertEquals(200, response.path("headers").path("status_code").asInt());
            assertEquals("ok", response.path("body").path("message").asString());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("body 自动转换为方法参数")
    void invokeWithBodyParameter() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "channel-request-2",
                  "path": "/test/echo",
                  "method": "POST",
                  "headers": {},
                  "body": {"name": "ping"}
                }
                """));

            JsonNode response = awaitFrame(handler);
            assertEquals(200, response.path("headers").path("status_code").asInt());
            assertEquals("ping", response.path("body").path("name").asString());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("返回 Flux 时按多帧推送")
    void streamResponse() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "channel-request-3",
                  "path": "/test/stream",
                  "method": "GET",
                  "headers": {},
                  "body": {}
                }
                """));

            int chunks = 0;
            boolean finished = false;
            while (!finished) {
                JsonNode response = awaitFrame(handler);
                assertEquals("channel-request-3", response.path("response_id").asString());
                JsonNode headers = response.path("headers");
                if (headers.path("is_final").asBoolean(false)) {
                    assertEquals("complete", headers.path("event_type").asString());
                    finished = true;
                } else {
                    assertEquals(206, headers.path("status_code").asInt());
                    assertEquals("chunk-" + (chunks + 1), response.path("body").asString());
                    chunks++;
                }
            }
            assertEquals(3, chunks);
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("通道响应使用统一的 snake_case 序列化配置")
    void responseUsesSnakeCase() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "channel-request-view",
                  "method": "GET",
                  "path": "/test/view"
                }
                """));
            JsonNode body = awaitFrame(handler).path("body");
            assertEquals("2026-01-01", body.path("created_at").asString());
            assertNull(body.get("createdAt"));
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("从 Exchange 取 sessionId，服务端再主动请求该客户端")
    void serverInitiatedRequest() throws Exception {
        RespondingHandler handler = new RespondingHandler();
        WebSocketSession session = connect(handler);
        try {
            // 客户端先请求一次，服务端方法通过 Exchange 拿到自己的 sessionId。
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "channel-request-4",
                  "path": "/test/session",
                  "method": "GET",
                  "headers": {},
                  "body": {}
                }
                """));

            JsonNode info = awaitFrame(handler);
            String sessionId = info.path("body").path("session_id").asString();
            assertFalse(sessionId.isBlank(), "服务端没有拿到 sessionId");

            // 用该 sessionId 定位客户端并发起请求，客户端响应后阻塞返回。
            FutureTask<JsonNode> task = new FutureTask<>(() ->
                channelHandler.requester(sessionId)
                    .request("GET", "/client/ping", Map.of()));
            Thread.ofVirtual().start(task);

            JsonNode body = task.get(5, TimeUnit.SECONDS);
            assertEquals("pong", body.path("message").asString());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("入站方法注入 requester，反向请求同一客户端")
    void handlerCanRequestClient() throws Exception {
        RespondingHandler handler = new RespondingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "channel-request-5",
                  "path": "/test/callback",
                  "method": "POST",
                  "headers": {},
                  "body": {"tool": "delete_file"}
                }
                """));
            JsonNode response = awaitFrame(handler);
            assertEquals("channel-request-5", response.path("response_id").asString());
            assertEquals(200, response.path("headers").path("status_code").asInt());
            assertEquals("allowed", response.path("body").path("decision").asString());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("入站方法反向请求客户端并接收多帧流式响应")
    void handlerCanStreamFromClient() throws Exception {
        RespondingHandler handler = new RespondingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "channel-request-stream",
                  "path": "/test/callback_stream",
                  "method": "GET",
                  "headers": {},
                  "body": {}
                }
                """));
            List<String> chunks = new ArrayList<>();
            boolean finished = false;
            while (!finished) {
                JsonNode response = awaitFrame(handler);
                assertEquals("channel-request-stream", response.path("response_id").asString());
                JsonNode headers = response.path("headers");
                if (headers.path("is_final").asBoolean(false)) {
                    assertEquals("complete", headers.path("event_type").asString());
                    finished = true;
                } else {
                    assertEquals(206, headers.path("status_code").asInt());
                    chunks.add(response.path("body").asString());
                }
            }
            assertEquals(List.of("part-1", "part-2"), chunks);
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("无法解析的帧直接丢弃，不返回任何帧")
    void malformedJsonIsDropped() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            for (int index = 0; index < 100; index++) {
                session.sendMessage(new TextMessage(index % 2 == 0 ? "{bad" : "not-json"));
            }

            assertNull(handler.messages.poll(300, TimeUnit.MILLISECONDS),
                "无法解析的帧不应返回响应");

            // 丢弃后连接仍然可用。
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "after-malformed",
                  "method": "GET",
                  "path": "/test/hello"
                }
                """));
            JsonNode response = awaitFrame(handler);
            assertEquals("after-malformed", response.path("response_id").asString());
            assertEquals(200, response.path("headers").path("status_code").asInt());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("可解析但不是 JSON 对象，返回 400")
    void nonObjectFrameReturns400() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("[]"));

            JsonNode response = awaitFrame(handler);
            assertEquals(400, response.path("headers").path("status_code").asInt());
            assertTrue(response.path("body").path("message").asString()
                .contains("JSON 对象"));
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("未知 frame_type 返回 400")
    void unknownFrameTypeReturns400() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("{\"frame_type\":\"subscribe\"}"));

            JsonNode response = awaitFrame(handler);
            assertEquals(400, response.path("headers").path("status_code").asInt());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("缺少 request_id 返回 400")
    void missingRequestIdReturns400() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "method": "GET",
                  "path": "/test/hello"
                }
                """));

            JsonNode response = awaitFrame(handler);
            assertEquals(400, response.path("headers").path("status_code").asInt());
            assertEquals("unknown", response.path("response_id").asString());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("path 不以 / 开头返回 400")
    void invalidPathReturns400() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "invalid-path",
                  "method": "GET",
                  "path": "test/hello"
                }
                """));

            JsonNode response = awaitFrame(handler);
            assertEquals(400, response.path("headers").path("status_code").asInt());
            assertEquals("invalid-path", response.path("response_id").asString());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("未知 path 返回 404")
    void unknownPathReturns404() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "unknown-path",
                  "method": "GET",
                  "path": "/test/missing"
                }
                """));

            JsonNode response = awaitFrame(handler);
            assertEquals(404, response.path("headers").path("status_code").asInt());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("handler 抛异常返回 500")
    void handlerFailureReturns500() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "server-fail",
                  "method": "GET",
                  "path": "/test/fail"
                }
                """));

            JsonNode response = awaitFrame(handler);
            assertEquals(500, response.path("headers").path("status_code").asInt());
            assertTrue(response.path("body").path("message").asString()
                .contains("server boom"));
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("客户端返回无法解析的 response 时丢弃，并保留原有超时")
    void malformedClientResponseIsDropped() throws Exception {
        MalformedRespondingHandler handler = new MalformedRespondingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("""
                {
                  "frame_type": "request",
                  "request_id": "short-timeout",
                  "method": "POST",
                  "path": "/test/callback_short"
                }
                """));

            JsonNode response = awaitFrame(handler);
            assertEquals("short-timeout", response.path("response_id").asString());
            assertEquals(504, response.path("headers").path("status_code").asInt());
            assertTrue(response.path("body").path("message").asString()
                .contains("超时"));
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @DisplayName("应用层 ping 帧由服务端直接应答 pong")
    void respondsToApplicationPing() throws Exception {
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            session.sendMessage(new TextMessage("{\"frame_type\":\"ping\",\"ts\":123456}"));
            JsonNode response = awaitFrame(handler);
            assertEquals("pong", response.path("frame_type").asString());
            assertEquals(123456L, response.path("ts").asLong());
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    private WebSocketSession connect(TextWebSocketHandler handler) throws Exception {
        return new StandardWebSocketClient()
            .execute(handler, "ws://127.0.0.1:" + port + "/v1/channel/ai")
            .get(5, TimeUnit.SECONDS);
    }

    private static JsonNode awaitFrame(CollectingHandler handler) throws Exception {
        String payload = handler.messages.poll(5, TimeUnit.SECONDS);
        assertNotNull(payload, "等待 WebSocket 响应超时");
        return JSON.readTree(payload);
    }

    static class CollectingHandler extends TextWebSocketHandler {
        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            messages.add(message.getPayload());
        }
    }

    /** 收到服务端 request 就回 response，用于验证出站流程。 */
    static final class RespondingHandler extends CollectingHandler {

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            JsonNode frame = JSON.readTree(message.getPayload());
            if ("request".equals(frame.path("frame_type").asString())) {
                String requestId = frame.path("request_id").asString();
                String path = frame.path("path").asString();
                try {
                    if ("/client/stream".equals(path)) {
                        session.sendMessage(new TextMessage("""
                            {
                              "frame_type": "response",
                              "response_id": "%s",
                              "path": "%s",
                              "headers": {"status_code": 206, "is_final": false, "event_type": "message"},
                              "body": "part-1"
                            }
                            """.formatted(requestId, path)));
                        session.sendMessage(new TextMessage("""
                            {
                              "frame_type": "response",
                              "response_id": "%s",
                              "path": "%s",
                              "headers": {"status_code": 206, "is_final": false, "event_type": "message"},
                              "body": "part-2"
                            }
                            """.formatted(requestId, path)));
                        session.sendMessage(new TextMessage("""
                            {
                              "frame_type": "response",
                              "response_id": "%s",
                              "path": "%s",
                              "headers": {"status_code": 200, "is_final": true, "event_type": "complete"}
                            }
                            """.formatted(requestId, path)));
                        return;
                    }
                    session.sendMessage(new TextMessage("""
                        {
                          "frame_type": "response",
                          "response_id": "%s",
                          "path": "%s",
                          "headers": {"status_code": 200, "is_final": true},
                          "body": {"message": "pong", "decision": "allowed"}
                        }
                        """.formatted(requestId, path)));
                } catch (java.io.IOException ex) {
                    throw new IllegalStateException(ex);
                }
                return;
            }
            super.handleTextMessage(session, message);
        }
    }

    /** 收到服务端 request 就回一段无法解析的内容。 */
    static final class MalformedRespondingHandler extends CollectingHandler {

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            JsonNode frame = JSON.readTree(message.getPayload());
            if ("request".equals(frame.path("frame_type").asString())) {
                try {
                    session.sendMessage(new TextMessage("{bad"));
                } catch (java.io.IOException ex) {
                    throw new IllegalStateException(ex);
                }
                return;
            }
            super.handleTextMessage(session, message);
        }
    }

    @Component
    public static class TestChannel {

        @Autowired
        private Requester requester;

        @Mapping("/test/hello")
        public Map<String, Object> hello() {
            return Map.of("message", "ok");
        }

        @Mapping("/test/view")
        public View view() {
            return new View("2026-01-01");
        }

        record View(String createdAt) {
        }

        @Mapping(value = "/test/echo", method = "POST")
        public Map<String, Object> echo(Map<String, Object> body) {
            return body;
        }

        @Mapping("/test/stream")
        public Flux<String> stream() {
            return Flux.just("chunk-1", "chunk-2", "chunk-3");
        }

        @Mapping("/test/session")
        public Map<String, Object> session(Exchange.Parameters parameters) {
            return Map.of("session_id", parameters.connectionId());
        }

        @Mapping("/test/fail")
        public Map<String, Object> fail() {
            throw new IllegalStateException("server boom");
        }

        @Mapping(value = "/test/callback", method = "POST")
        public Map<String, Object> callback(Exchange.Parameters parameters) {
            // requester 是注入的代理字段，调用时自动切到当前会话
            JsonNode answer = requester.request(
                "POST", "/client/tool_confirmation", parameters.body());
            return Map.of("decision", answer.path("decision").asString());
        }

        @Mapping(value = "/test/callback_short", method = "POST")
        public Map<String, Object> callbackShort() {
            requester.request("POST", "/client/tool_confirmation", Map.of(),
                Map.of(), Duration.ofMillis(300));
            return Map.of("decision", "unexpected");
        }

        @Mapping("/test/callback_stream")
        public Flux<String> callbackStream() {
            return requester.stream("GET", "/client/stream", Map.of())
                .map(body -> body.asString());
        }
    }
}
