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
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * WebSocket 传输适配器：唯一和 WebSocket 绑定的组件。
 *
 * <ul>
 *   <li>入站：把文本帧解析成 {@link ChannelExchange}，交给 {@link ChannelDispatcher}，
 *       返回值由 exchange 的 writer 写回；</li>
 *   <li>出站：为某条连接创建（复用）{@link ChannelRequester}，它天然绑定该连接的通道；</li>
 *   <li>response 帧：交给对应连接的 requester 完成阻塞等待。</li>
 * </ul>
 */
@Slf4j
@Component
public class ChannelWebSocketHandler extends TextWebSocketHandler implements WebSocketConfigurer {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ChannelDispatcher dispatcher;
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, SessionChannelRequester> requesters = new ConcurrentHashMap<>();

    public ChannelWebSocketHandler(ChannelDispatcher dispatcher) {
        this.dispatcher = dispatcher;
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
        SessionChannelRequester requester = requesters.remove(session.getId());
        if (requester != null) {
            requester.close("WebSocket 连接已关闭: " + session.getId());
        }
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JsonNode frame;
        try {
            frame = JSON.readTree(message.getPayload());
        } catch (RuntimeException ex) {
            // 无法解析的帧直接丢弃：不返回任何帧，避免对端异常重试形成数据包风暴。
            log.debug("[CHANNEL][WS] 丢弃无法解析的帧: {}", ex.getMessage());
            return;
        }

        if (frame == null || !frame.isObject()) {
            // JSON 可解析，但不是协议要求的对象，返回 400。
            send(session, error(400, "帧必须是 JSON 对象"));
            return;
        }

        String frameType = text(frame, "frame_type");
        if ("response".equals(frameType)) {
            sessionRequester(session).acceptResponse(frame);
            return;
        }
        if (!"request".equals(frameType)) {
            send(session, error(400, "不支持的 frame_type: " + frameType));
            return;
        }

        ChannelExchange exchange = exchange(session, frame);
        // 入站处理放到虚拟线程：业务方法可能通过 requester 反向请求同一个客户端，
        // 如果占用 WS 接收线程，响应帧无法被处理，会一直等到超时。
        Thread.startVirtualThread(() -> dispatch(session, exchange));
    }

    private void dispatch(WebSocketSession session, ChannelExchange exchange) {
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
    public ChannelRequester requester(WebSocketSession session) {
        return sessionRequester(session);
    }

    private SessionChannelRequester sessionRequester(WebSocketSession session) {
        return requesters.computeIfAbsent(session.getId(),
            id -> new SessionChannelRequester(writer(session)));
    }

    /**
     * 按会话 id 获取主动请求器；业务代码只需要会话 id，不需要认识 WebSocket。
     *
     * @throws IllegalStateException 会话不存在或已关闭
     */
    public ChannelRequester requester(String sessionId) {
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
    private ChannelExchange exchange(WebSocketSession session, JsonNode frame) {
        String method = text(frame, "method");
        if (method == null || method.isBlank()) {
            method = "GET";
        }
        ChannelExchange.Parameters parameters = new ChannelExchange.Parameters(
            session.getId(),
            text(frame, "request_id"),
            method.toUpperCase(Locale.ROOT),
            text(frame, "path"),
            headers(frame.path("headers")),
            frame.get("body"));
        return new ChannelExchange(parameters, writer(session), requester(session));
    }

    private ChannelExchange.Writer writer(WebSocketSession session) {
        return frame -> send(session, frame);
    }

    private void send(WebSocketSession session, Map<String, Object> frame) {
        if (!session.isOpen()) {
            return;
        }
        try {
            String payload = JSON.writeValueAsString(frame);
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
}
