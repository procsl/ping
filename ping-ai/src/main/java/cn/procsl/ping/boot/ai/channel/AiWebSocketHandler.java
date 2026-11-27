package cn.procsl.ping.boot.ai.channel;

import cn.procsl.ping.boot.ai.config.PingAiProperties;
import cn.procsl.ping.boot.ai.orchestrator.ChatRuntime;
import cn.procsl.ping.boot.ai.orchestrator.ChatOrchestrator;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ArrayNode;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * WS 端点 /ai/channel 的消息分发（Q30：chat / stop / ping / resume + answer 5 种入站帧）。
 * 服务端心跳判死：90s 收不到任何消息关闭连接（实现约定 2）。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class AiWebSocketHandler extends TextWebSocketHandler {

    final ChatRuntime runtime;
    final ChannelRegistry registry;
    final ObjectMapper objectMapper;
    final PingAiProperties properties;

    /**
     * 连接 id → 活跃连接与最后收帧时间
     */
    final ConcurrentMap<String, Conn> connections = new ConcurrentHashMap<>();

    final ScheduledExecutorService idleSweeper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ai-ws-idle-sweeper");
        t.setDaemon(true);
        return t;
    });

    static final class Conn {

        final WebSocketSession session;
        volatile long lastReceivedAt;

        Conn(WebSocketSession session, long lastReceivedAt) {
            this.session = session;
            this.lastReceivedAt = lastReceivedAt;
        }

        void touch(long at) {
            this.lastReceivedAt = at;
        }
    }

    @PostConstruct
    void startSweeper() {
        long sweepMs = properties.getWsIdleSweepMs();
        idleSweeper.scheduleAtFixedRate(this::sweepIdle, sweepMs, sweepMs, TimeUnit.MILLISECONDS);
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        connections.put(session.getId(), new Conn(session, System.currentTimeMillis()));
        log.debug("WS 连接建立 {}", session.getId());
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        Conn conn = connections.get(session.getId());
        if (conn != null) {
            conn.touch(System.currentTimeMillis());
        }
        try {
            JsonNode frame = objectMapper.readTree(message.getPayload());
            String type = frame.path("type").asText("");
            switch (type) {
                case "ping" -> registry.reply(session, WsFrames.PongFrame.of());
                case "chat" -> {
                    Long sessionId = frame.path("session_id").asLong(0);
                    String content = frame.path("content").asText("");
                    ArrayNode media = frame.path("media").isArray()
                        ? (ArrayNode) frame.get("media") : null;
                    runtime.chat(sessionId, content, media, session);
                }
                case "stop" -> runtime.stop(frame.path("session_id").asLong(0));
                case "resume" -> runtime.resume(
                    frame.path("session_id").asLong(0),
                    frame.path("order_id").asLong(0),
                    session);
                case "answer" -> {
                    // 用户回答 ask_user 提问（状态机 Answer 事件）
                    Long sessionId = frame.path("session_id").asLong(0);
                    String toolCallId = frame.path("tool_call_id").asText("");
                    String text = frame.path("text").asText("");
                    if (!runtime.answer(sessionId, toolCallId, text)) {
                        registry.reply(session, WsFrames.ErrorFrame.of(
                            sessionId, "没有等待中的提问", "NO_PENDING_ASK"));
                    }
                }
                default -> log.warn("未知 WS 消息类型: {}", type);
            }
        } catch (Exception e) {
            log.warn("WS 消息处理失败: {}", e.getMessage());
            registry.reply(session, WsFrames.ErrorFrame.of(null, "消息处理失败: " + e.getMessage(), "BAD_FRAME"));
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        connections.remove(session.getId());
        registry.unbind(session);
        log.debug("WS 连接关闭 {}", session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        connections.remove(session.getId());
        registry.unbind(session);
    }

    /**
     * 90s 无任何入站消息 → 关闭连接（关闭回调解绑会话，前端走重连恢复）
     */
    void sweepIdle() {
        long now = System.currentTimeMillis();
        long timeout = properties.getWsIdleTimeoutMs();
        connections.forEach((id, conn) -> {
            if (now - conn.lastReceivedAt > timeout) {
                log.debug("WS 心跳超时关闭 {}", id);
                try {
                    conn.session.close(CloseStatus.NORMAL.withReason("idle timeout"));
                } catch (Exception e) {
                    log.debug("关闭超时连接失败: {}", e.getMessage());
                }
            }
        });
    }

    @PreDestroy
    void shutdown() {
        idleSweeper.shutdownNow();
    }
}
