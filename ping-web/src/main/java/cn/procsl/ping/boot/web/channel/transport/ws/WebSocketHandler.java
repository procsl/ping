package cn.procsl.ping.boot.web.channel.transport.ws;

import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.web.channel.dispatch.Dispatcher;
import cn.procsl.ping.boot.web.channel.dispatch.Exchange;
import cn.procsl.ping.boot.web.channel.outbound.Requester;
import cn.procsl.ping.boot.web.channel.protocol.Frame;
import cn.procsl.ping.boot.web.channel.protocol.FrameType;
import cn.procsl.ping.boot.web.channel.protocol.FrameWriter;
import cn.procsl.ping.boot.web.channel.protocol.PingFrame;
import cn.procsl.ping.boot.web.channel.protocol.PongFrame;
import cn.procsl.ping.boot.web.channel.protocol.RequestFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseHeaders;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.context.ApplicationContext;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.Locale;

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
public final class WebSocketHandler extends TextWebSocketHandler
    implements WebSocketConfigurer, SmartInitializingSingleton {

    private final Dispatcher dispatcher;
    private final FrameCodec codec;
    private final JsonMapper json;
    private final ConnectionRegistry connections;

    public WebSocketHandler(ApplicationContext applicationContext, JsonMapper json) {
        this.json = json;
        this.codec = new FrameCodec(json);
        this.dispatcher = new Dispatcher(applicationContext, json);
        this.connections = new ConnectionRegistry(json, this::writer);
    }

    @Override
    public void afterSingletonsInstantiated() {
        dispatcher.scanHandlers();
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(this, "/v1/channel/**")
            .setAllowedOriginPatterns("*");
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        connections.open(session);
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        connections.close(session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        JsonNode node;
        try {
            node = codec.readTree(message.getPayload());
        } catch (RuntimeException ex) {
            // 无法解析的帧直接丢弃：不返回任何帧，避免对端异常重试形成数据包风暴。
            log.debug("[CHANNEL][WS] 丢弃无法解析的帧: {}", ex.getMessage());
            return;
        }

        Frame frame;
        try {
            frame = codec.decode(node);
        } catch (IllegalArgumentException ex) {
            send(session, error(400, ex.getMessage()));
            return;
        }

        if (frame instanceof PingFrame ping) {
            send(session, new PongFrame(ping.ts()));
            return;
        }
        if (frame instanceof PongFrame) {
            send(session, error(400, "不支持的 frame_type: " + FrameType.PONG.value()));
            return;
        }
        if (frame instanceof ResponseFrame response) {
            connections.requester(session).acceptResponse(response);
            return;
        }
        if (frame instanceof RequestFrame request) {
            Exchange exchange = exchange(session, request);
            // 入站处理放到虚拟线程：业务方法可能通过 requester 反向请求同一个客户端，
            // 如果占用 WS 接收线程，响应帧无法被处理，会一直等到超时。
            Thread.startVirtualThread(() -> dispatch(session, exchange));
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("[CHANNEL][WS] 传输异常: {}", exception.getMessage());
        connections.close(session);
        closeQuietly(session);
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
        return connections.requester(session);
    }

    /**
     * 按会话 id 获取主动请求器；业务代码只需要会话 id，不需要认识 WebSocket。
     *
     * @throws IllegalStateException 会话不存在或已关闭
     */
    public Requester requester(String sessionId) {
        return connections.requester(sessionId);
    }

    /** 把请求帧解析成统一包装对象；这是入站流程的解析入口。 */
    private Exchange exchange(WebSocketSession session, RequestFrame frame) {
        Exchange.Parameters parameters = new Exchange.Parameters(
            session.getId(),
            frame.requestId(),
            exchangeMethod(frame.method()),
            frame.path(),
            frame.headers(),
            frame.body());
        return new Exchange(parameters, writer(session), connections.requester(session));
    }

    private static String exchangeMethod(String method) {
        if (method == null || method.isBlank()) {
            return "GET";
        }
        return method.toUpperCase(Locale.ROOT);
    }

    private FrameWriter writer(WebSocketSession session) {
        return frame -> send(session, frame);
    }

    private void send(WebSocketSession session, Frame frame) {
        if (!session.isOpen()) {
            return;
        }
        try {
            String payload = codec.encode(frame);
            synchronized (session) {
                session.sendMessage(new TextMessage(payload));
            }
        } catch (IOException | RuntimeException ex) {
            connections.close(session);
            closeQuietly(session);
        }
    }

    private ResponseFrame error(String message) {
        return error(500, message);
    }

    private ResponseFrame error(int statusCode, String message) {
        ResponseHeaders headers = new ResponseHeaders(statusCode, null, true);
        JsonNode body = json.valueToTree(ErrorVO.builder("CHANNEL_ERROR",
            message == null ? "unknown" : message));
        return new ResponseFrame("unknown", "", headers, body);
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
