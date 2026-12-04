package cn.procsl.ping.boot.ai.ws;

import cn.procsl.ping.boot.ai.agent.RunService;
import cn.procsl.ping.boot.ai.agent.RunEvent;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * Agent WebSocket 入口。连接只负责订阅事件；断线不会中断 run，重连用 subscribe + lastSeq 回放。
 */
@Component
public class RunWebSocketHandler extends TextWebSocketHandler {

    private final RunService runService;
    private final JsonMapper jsonMapper;
    private final Map<String, WebSocketSession> sessions = new ConcurrentHashMap<>();
    private final Map<String, Subscription> subscriptions = new ConcurrentHashMap<>();

    public RunWebSocketHandler(
        RunService runService,
        @Qualifier("wsJsonMapper") JsonMapper jsonMapper
    ) {
        this.runService = runService;
        this.jsonMapper = jsonMapper;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) {
        sessions.put(session.getId(), session);
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        try {
            JsonNode frame = jsonMapper.readTree(message.getPayload());
            String type = text(frame, "type");
            switch (type) {
                case "send" -> handleSend(session, frame);
                case "subscribe" -> handleSubscribe(session, frame);
                case "tool_decision" -> handleToolDecision(session, frame);
                case "tool_input" -> handleToolInput(session, frame);
                case "interrupt" -> handleInterrupt(session, frame);
                case "ping" -> send(session, Map.of("type", "pong"));
                default -> sendError(session, "UNKNOWN_FRAME", "未知帧类型: " + type);
            }
        } catch (RuntimeException ex) {
            sendError(session, "BAD_FRAME", ex.getMessage());
        }
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        unsubscribe(session.getId());
        sessions.remove(session.getId());
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        unsubscribe(session.getId());
        sessions.remove(session.getId());
        try {
            session.close(CloseStatus.SERVER_ERROR);
        } catch (IOException ignored) {
            // already closed
        }
    }

    private void handleSend(WebSocketSession session, JsonNode frame) {
        String sessionId = text(frame, "sessionId");
        String text = text(frame, "text");
        String requestId = textOrNull(frame, "requestId");
        try {
            String runId = runService.start(sessionId, text, requestId);
            subscribe(session, runId, 0L);
        } catch (RuntimeException ex) {
            sendError(session, "RUN_REJECTED", ex.getMessage());
        }
    }

    private void handleSubscribe(WebSocketSession session, JsonNode frame) {
        String runId = textOrNull(frame, "runId");
        if (runId == null) {
            String sessionId = text(frame, "sessionId");
            try {
                runId = runService.latestRunId(sessionId);
            } catch (RuntimeException ex) {
                sendError(session, "NO_RUN", ex.getMessage());
                return;
            }
        }
        long lastSeq = frame.path("lastSeq").asLong(0);
        subscribe(session, runId, lastSeq);
    }

    private void handleToolDecision(WebSocketSession session, JsonNode frame) {
        try {
            runService.decide(
                text(frame, "runId"),
                text(frame, "toolCallId"),
                frame.path("allowed").asBoolean(false),
                textOrNull(frame, "message"));
        } catch (RuntimeException ex) {
            sendError(session, "TOOL_DECISION_REJECTED", ex.getMessage());
        }
    }

    private void handleToolInput(WebSocketSession session, JsonNode frame) {
        try {
            runService.input(
                text(frame, "runId"),
                text(frame, "toolCallId"),
                textOrNull(frame, "input"));
        } catch (RuntimeException ex) {
            sendError(session, "TOOL_INPUT_REJECTED", ex.getMessage());
        }
    }

    private void handleInterrupt(WebSocketSession session, JsonNode frame) {
        try {
            runService.interrupt(
                text(frame, "runId"),
                textOrNull(frame, "reason"));
        } catch (RuntimeException ex) {
            sendError(session, "INTERRUPT_REJECTED", ex.getMessage());
        }
    }

    private void subscribe(WebSocketSession session, String runId, long lastSeq) {
        unsubscribe(session.getId());
        Consumer<RunEvent> consumer = event -> sendEvent(session, event);
        try {
            runService.subscribe(runId, lastSeq, consumer);
            subscriptions.put(session.getId(), new Subscription(runId, consumer));
        } catch (RuntimeException ex) {
            sendError(session, "SUBSCRIBE_REJECTED", ex.getMessage());
        }
    }

    private void unsubscribe(String wsSessionId) {
        Subscription subscription = subscriptions.remove(wsSessionId);
        if (subscription != null) {
            runService.unsubscribe(subscription.runId(), subscription.consumer());
        }
    }

    private void sendEvent(WebSocketSession session, RunEvent event) {
        try {
            sendRaw(session, jsonMapper.writeValueAsString(event));
        } catch (RuntimeException ex) {
            closeQuietly(session);
        }
    }

    private void sendError(WebSocketSession session, String code, String message) {
        Map<String, Object> error = new LinkedHashMap<>();
        error.put("type", "error");
        error.put("code", code);
        error.put("message", message == null ? "unknown" : message);
        send(session, error);
    }

    private void send(WebSocketSession session, Map<String, Object> frame) {
        try {
            sendRaw(session, jsonMapper.writeValueAsString(frame));
        } catch (RuntimeException ex) {
            closeQuietly(session);
        }
    }

    private void sendRaw(WebSocketSession session, String payload) {
        if (!session.isOpen()) {
            return;
        }
        synchronized (session) {
            try {
                session.sendMessage(new TextMessage(payload));
            } catch (IOException ex) {
                closeQuietly(session);
            }
        }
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

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? "" : value.asString();
    }

    private static String textOrNull(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }

    private record Subscription(String runId, Consumer<RunEvent> consumer) {
    }
}
