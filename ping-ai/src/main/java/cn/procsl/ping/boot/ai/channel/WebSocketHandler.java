package cn.procsl.ping.boot.ai.channel;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * WebSocket 传输适配器：唯一和 WebSocket 绑定的组件。
 *
 * <ul>
 *   <li>入站：把文本帧解析成 {@link Exchange}，交给 {@link Dispatcher}，
 *       返回值由 exchange 的 writer 写回；</li>
 *   <li>出站：为某条连接创建（复用）{@link Requester}，它天然绑定该连接的通道；</li>
 *   <li>response 帧：交给对应连接的 requester 完成阻塞等待。</li>
 * </ul>
 */
@Slf4j
@Component
public class WebSocketHandler extends TextWebSocketHandler implements WebSocketConfigurer {

    private final Dispatcher dispatcher;
    private final JsonMapper json;
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, SessionRequester> requesters = new ConcurrentHashMap<>();

    public WebSocketHandler(Dispatcher dispatcher, JsonMapper json) {
        this.dispatcher = dispatcher;
        this.json = json;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/v1/channel/ai")
            .setAllowedOriginPatterns("*");
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.put(session.getId(), session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        sessions.remove(session.getId());
        SessionRequester requester = requesters.remove(session.getId());
        if (requester != null) {
            requester.close("WebSocket 连接已关闭: " + session.getId());
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JsonNode frame = parseFrame(message);
        if (frame == null) {
            return;
        }
        if (!frame.isObject()) {
            send(session, error(400, "帧必须是 JSON 对象"));
            return;
        }

        String frameType = text(frame, "frame_type");
        if ("ping".equals(frameType)) {
            Map<String, Object> pong = new LinkedHashMap<>();
            pong.put("frame_type", "pong");
            pong.put("ts", frame.path("ts").isNumber() ? frame.get("ts").asLong() : System.currentTimeMillis());
            send(session, pong);
            return;
        }
        if ("response".equals(frameType)) {
            sessionRequester(session).acceptResponse(frame);
            return;
        }
        if (!"request".equals(frameType)) {
            send(session, error(400, "不支持的 frame_type: " + frameType));
            return;
        }

        Exchange exchange = exchange(session, frame);
        // 入站处理放到虚拟线程：业务方法可能通过 requester 反向请求同一个客户端，
        // 如果占用 WS 接收线程，响应帧无法被处理，会一直等到超时。
        Thread.startVirtualThread(() -> dispatch(session, exchange));
    }

    private JsonNode parseFrame(TextMessage message) {
        try {
            return json.readTree(message.getPayload());
        } catch (RuntimeException ex) {
            // 无法解析的帧直接丢弃：不返回任何帧，避免对端异常重试形成数据包风暴。
            log.debug("[CHANNEL][WS] 丢弃无法解析的帧: {}", ex.getMessage());
            return null;
        }
    }

    private void dispatch(WebSocketSession session, Exchange exchange) {
        try {
            dispatcher.handle(exchange);
        } catch (RuntimeException ex) {
            log.warn("[CHANNEL][WS] dispatch failed: {}", ex.getMessage(), ex);
            send(session, error(ex.getMessage()));
        }
    }

    /**
     * 为一条连接创建（或复用）主动请求器；同一个连接返回同一个实例。
     */
    public Requester requester(WebSocketSession session) {
        return sessionRequester(session);
    }

    private SessionRequester sessionRequester(WebSocketSession session) {
        return requesters.computeIfAbsent(session.getId(),
            id -> new SessionRequester(writer(session), json));
    }

    /**
     * 按会话 id 获取主动请求器；业务代码只需要会话 id，不需要认识 WebSocket。
     *
     * @throws IllegalStateException 会话不存在或已关闭
     */
    public Requester requester(String sessionId) {
        WebSocketSession session = sessions.get(sessionId);
        if (session == null || !session.isOpen()) {
            throw new IllegalStateException("通道会话不存在或已关闭: " + sessionId);
        }
        return requester(session);
    }

    /** 当前建立的会话 id。 */
    public Set<String> sessionIds() {
        return Set.copyOf(sessions.keySet());
    }

    /** 把文本帧解析成统一包装对象；这是入站流程的解析入口。 */
    private Exchange exchange(WebSocketSession session, JsonNode frame) {
        Exchange.Parameters parameters = new Exchange.Parameters(
            session.getId(),
            text(frame, "request_id"),
            exchangeMethod(frame),
            text(frame, "path"),
            headers(frame.path("headers")),
            frame.get("body"));
        return new Exchange(parameters, writer(session), requester(session));
    }

    private static String exchangeMethod(JsonNode frame) {
        String method = text(frame, "method");
        if (method == null || method.isBlank()) {
            return "GET";
        }
        return method.toUpperCase(Locale.ROOT);
    }

    private Exchange.Writer writer(WebSocketSession session) {
        return frame -> send(session, frame);
    }

    private void send(WebSocketSession session, Map<String, Object> frame) {
        if (!session.isOpen()) {
            return;
        }
        try {
            String payload = json.writeValueAsString(frame);
            synchronized (session) {
                session.sendMessage(new TextMessage(payload));
            }
        } catch (IOException | RuntimeException ex) {
            closeQuietly(session);
        }
    }

    private static Map<String, String> headers(JsonNode node) {
        Map<String, String> headers = new LinkedHashMap<>();
        if (node != null && node.isObject()) {
            node.properties().forEach(entry ->
                headers.put(entry.getKey(), entry.getValue().asString()));
        }
        return headers;
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    private Map<String, Object> error(String message) {
        return error(500, message);
    }

    private Map<String, Object> error(int statusCode, String message) {
        Map<String, Object> headers = new LinkedHashMap<>();
        headers.put("status_code", statusCode);
        headers.put("content_type", "application/json");
        headers.put("is_final", true);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", "CHANNEL_ERROR");
        body.put("error_message", message == null ? "unknown" : message);

        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("frame_type", "response");
        frame.put("response_id", "unknown");
        frame.put("path", "");
        frame.put("headers", headers);
        frame.put("body", body);
        return frame;
    }

    private void closeQuietly(WebSocketSession session) {
        try {
            if (session.isOpen()) {
                session.close(CloseStatus.SERVER_ERROR);
            }
        } catch (IOException ignored) {
            // already closed
        }
    }

    /**
     * 绑定到某一条具体通道的主动请求器。
     *
     * <p>由传输适配器创建（例如 {@code WebSocketHandler#requester}），
     * 内部只持有 {@link Exchange.Writer}，不认识 WebSocket。
     * 业务侧不要直接注入它，注入的是线程感知的 {@link RequesterProxy}。</p>
     */
    static final class SessionRequester implements Requester {

        private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

        private final Exchange.Writer writer;
        private final JsonMapper json;
        private final Map<String, BlockingQueue<JsonNode>> pending = new ConcurrentHashMap<>();

        SessionRequester(Exchange.Writer writer, JsonMapper json) {
            this.writer = writer;
            this.json = json;
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            return request(method, path, body, Map.of(), DEFAULT_TIMEOUT);
        }

        @Override
        public JsonNode request(String method, String path, Object body,
                                Map<String, String> headers) {
            return request(method, path, body, headers, DEFAULT_TIMEOUT);
        }

        @Override
        public JsonNode request(String method, String path, Object body,
                                Map<String, String> headers, Duration timeout) {
            String requestId = UUID.randomUUID().toString();
            BlockingQueue<JsonNode> responseQueue = new LinkedBlockingQueue<>(1);
            pending.put(requestId, responseQueue);

            try {
                writer.write(requestFrame(requestId, method, path, body, headers));
                return awaitResponse(path, responseQueue, timeout);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new RequestException(500, "通道请求被中断");
            } finally {
                pending.remove(requestId);
            }
        }

        private Map<String, Object> requestFrame(String requestId, String method,
                                                 String path, Object body,
                                                 Map<String, String> headers) {
            Map<String, Object> frame = new LinkedHashMap<>();
            frame.put("frame_type", "request");
            frame.put("request_id", requestId);
            frame.put("method", method);
            frame.put("path", path);
            frame.put("headers", headers == null ? Map.of() : headers);
            frame.put("body", body);
            return frame;
        }

        private JsonNode awaitResponse(String path, BlockingQueue<JsonNode> responseQueue,
                                       Duration timeout) throws InterruptedException {
            JsonNode response = responseQueue.poll(
                timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (response == null) {
                throw new RequestException(504, "通道请求超时: " + path);
            }
            JsonNode responseHeaders = response.path("headers");
            int statusCode = responseHeaders.path("status_code").asInt(200);
            JsonNode responseBody = response.get("body");
            if (statusCode >= 400) {
                throw new RequestException(statusCode, errorMessage(responseBody));
            }
            return responseBody;
        }

        /** 收到对端发回的 response 帧；返回 true 表示命中了本地未完成请求。 */
        boolean acceptResponse(JsonNode frame) {
            String responseId = text(frame, "response_id");
            if (responseId == null) {
                return false;
            }
            if (!frame.path("headers").path("is_final").asBoolean(true)) {
                return false;
            }
            BlockingQueue<JsonNode> queue = pending.get(responseId);
            return queue != null && queue.offer(frame);
        }

        /** 连接关闭时唤醒所有等待者，避免阻塞到超时。 */
        void close(String reason) {
            JsonNode closed = closedFrame(reason);
            for (BlockingQueue<JsonNode> queue : pending.values()) {
                if (!queue.offer(closed)) {
                    log.debug("[CHANNEL][WS] 关闭唤醒帧未入队，等待队列可能已有响应");
                }
            }
        }

        private JsonNode closedFrame(String reason) {
            Map<String, Object> headers = Map.of(
                "status_code", 500,
                "is_final", true);
            Map<String, Object> body = Map.of(
                "error_code", "CHANNEL_CLOSED",
                "error_message", reason == null ? "通道已关闭" : reason);
            Map<String, Object> frame = Map.of(
                "frame_type", "response",
                "response_id", "",
                "path", "",
                "headers", headers,
                "body", body);
            return json.valueToTree(frame);
        }

        private static String errorMessage(JsonNode body) {
            if (body != null && body.isObject() && body.hasNonNull("error_message")) {
                return body.get("error_message").asString();
            }
            return body == null ? "channel request failed" : body.toString();
        }

        private static String text(JsonNode node, String field) {
            JsonNode value = node.path(field);
            return value.isMissingNode() || value.isNull() ? null : value.asString();
        }
    }
}
