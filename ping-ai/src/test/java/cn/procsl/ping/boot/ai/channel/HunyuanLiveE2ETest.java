package cn.procsl.ping.boot.ai.channel;

import cn.procsl.ping.boot.ai.AgentApplication;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.junit.jupiter.api.condition.EnabledIf;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.fail;

@Slf4j
@Tag("live")
@EnabledIf(value = "liveEnabled", disabledReason =
    "真实模型测试默认关闭，设置 -Dping.ai.live=true 或 PING_AI_LIVE=true 后执行")
@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT
)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@DisplayName("WorkBuddy 混元 AI 全流程")
class HunyuanLiveE2ETest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration LIVE_TIMEOUT = Duration.ofMinutes(5);
    private static final String TOOL_PROMPT =
        "请必须且只调用一次 shell 工具执行 pwd 命令，再根据工具结果用一句中文回答当前目录，不要再次调用工具。";
    private static final String CHAT_PROMPT =
        "这是一次纯文本对话，请不要调用任何工具，只回复：OK。";
    private static final String LONG_PROMPT =
        "请写一篇至少 5000 字的中文技术文章，主题是 Java 虚拟线程，要求分章节、分段详细输出，不要省略。";

    @LocalServerPort
    private int port;

    public static boolean liveEnabled() {
        return "true".equalsIgnoreCase(System.getProperty("ping.ai.live"))
            || "true".equalsIgnoreCase(System.getenv("PING_AI_LIVE"));
    }

    @Test
    @Order(1)
    @DisplayName("普通对话流式返回并持久化")
    void completesNormalChat() throws Exception {
        RestClient rest = rest();
        String sessionId = createSession(rest, "hunyuan-live-chat");
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            sendRequest(session, "chat-1", "POST",
                "/v1/ai/sessions/" + sessionId + "/messages",
                Map.of("text", CHAT_PROMPT));
            List<JsonNode> events = events(awaitFrames(handler, "chat-1", 200));
            assertNoError(events);
            assertNull(findEvent(events, "llm.approval_required"),
                () -> "纯文本对话不应进入工具审批: " + events);
            assertNotNull(findEvent(events, "llm.done"),
                () -> "回合没有正常结束: " + events);
            String answer = textContent(events);
            assertFalse(answer.isBlank(),
                () -> "模型没有返回文本内容: " + events);
            log.info("[LIVE-E2E][CHAT] sessionId={}, answer={}", sessionId, answer);

            JsonNode state = getState(rest, sessionId);
            assertEquals("END_TURN", state.path("stop_reason").asString());
            assertTrue(pendingMissing(state));
            JsonNode messages = getMessages(rest, sessionId);
            assertTrue(hasMessageType(messages, "user"),
                () -> "消息历史缺少用户消息: " + messages);
            assertTrue(hasMessageType(messages, "assistant"),
                () -> "消息历史缺少助手消息: " + messages);
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @Order(2)
    @DisplayName("工具审批通过、参数校验并恢复完成回合")
    void approvesToolAndPersists() throws Exception {
        RestClient rest = rest();
        String sessionId = createSession(rest, "hunyuan-live-approve");
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            JsonNode approval = toolApprovalPayload(session, handler,
                sessionId, "approve-1");
            String questionId = approval.path("question_id").asString();
            List<Map<String, Object>> decisions = decisions(approval, true, "");

            List<JsonNode> invalidQuestion = awaitStateFrames(session, handler,
                "approve-invalid", 409, sessionId,
                Map.of("approval", decisionsBody("expired-question", decisions)));
            assertChannelError(invalidQuestion, "APPROVAL_EXPIRED");

            List<JsonNode> missingDecision = awaitStateFrames(session, handler,
                "approve-missing", 400, sessionId,
                Map.of("approval", decisionsBody(questionId, List.of())));
            assertChannelError(missingDecision, "INVALID_DECISIONS");

            JsonNode parkedState = getState(rest, sessionId);
            assertEquals("REQUIRES_ACTION", parkedState.path("stop_reason").asString());
            assertEquals(questionId,
                parkedState.path("pending_approval").path("question_id").asString());

            sendRequest(session, "approve-2", "POST",
                "/v1/ai/sessions/" + sessionId + "/messages",
                Map.of("approval", decisionsBody(questionId, decisions)));
            List<JsonNode> events = events(awaitFrames(handler, "approve-2", 200));
            assertNoError(events);
            JsonNode toolResult = findEvent(events, "llm.tool_result");
            assertNotNull(toolResult, () -> "缺少工具结果事件: " + events);
            assertFalse(toolResult.path("payload").path("is_error").asBoolean(true),
                () -> "工具执行失败: " + toolResult);
            assertNotNull(findEvent(events, "llm.done"),
                () -> "回合没有正常结束: " + events);
            String answer = textContent(events);
            assertFalse(answer.isBlank(),
                () -> "模型没有返回文本内容: " + events);
            log.info("[LIVE-E2E][APPROVE] sessionId={}, questionId={}, answer={}",
                sessionId, questionId, answer);

            JsonNode finalState = getState(rest, sessionId);
            assertEquals("END_TURN", finalState.path("stop_reason").asString());
            assertTrue(pendingMissing(finalState));
            JsonNode messages = getMessages(rest, sessionId);
            assertTrue(hasMessageType(messages, "user"),
                () -> "消息历史缺少用户消息: " + messages);
            assertTrue(hasMessageType(messages, "assistant"),
                () -> "消息历史缺少助手消息: " + messages);
            assertTrue(hasMessageType(messages, "tool"),
                () -> "消息历史缺少工具消息: " + messages);
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @Order(3)
    @DisplayName("工具审批拒绝、等待审批时禁止取消并恢复完成回合")
    void deniesToolAndPersists() throws Exception {
        RestClient rest = rest();
        String sessionId = createSession(rest, "hunyuan-live-deny");
        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            JsonNode approval = toolApprovalPayload(session, handler,
                sessionId, "deny-1");
            String questionId = approval.path("question_id").asString();

            sendRequest(session, "deny-cancel", "PUT",
                "/v1/ai/sessions/" + sessionId, Map.of("cancel", true));
            List<JsonNode> cancelFrames = awaitFrames(handler, "deny-cancel", 409);
            assertChannelError(cancelFrames, "APPROVAL_PENDING");

            String denyReason = "用户拒绝调用工具";
            List<Map<String, Object>> decisions = decisions(approval, false, denyReason);
            sendRequest(session, "deny-2", "POST",
                "/v1/ai/sessions/" + sessionId + "/messages",
                Map.of("approval", decisionsBody(questionId, decisions)));
            List<JsonNode> events = events(awaitFrames(handler, "deny-2", 200));
            assertNoError(events);
            JsonNode toolResult = findEvent(events, "llm.tool_result");
            assertNotNull(toolResult, () -> "缺少工具结果事件: " + events);
            String result = toolResult.path("payload").path("result").asString();
            assertTrue(result.contains(denyReason),
                () -> "拒绝原因没有回传模型: " + toolResult);
            assertNotNull(findEvent(events, "llm.done"),
                () -> "回合没有正常结束: " + events);
            String answer = textContent(events);
            assertFalse(answer.isBlank(),
                () -> "模型没有返回文本内容: " + events);
            log.info("[LIVE-E2E][DENY] sessionId={}, questionId={}, result={}, answer={}",
                sessionId, questionId, result, answer);

            JsonNode finalState = getState(rest, sessionId);
            assertEquals("END_TURN", finalState.path("stop_reason").asString());
            assertTrue(pendingMissing(finalState));
            JsonNode messages = getMessages(rest, sessionId);
            assertTrue(hasMessageType(messages, "tool"),
                () -> "消息历史缺少工具消息: " + messages);
        } finally {
            session.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @Order(4)
    @DisplayName("运行中拒绝并发消息和删除，取消后保存部分回复")
    void cancelsRunningChatAndPersistsPartialReply() throws Exception {
        RestClient rest = rest();
        String sessionId = createSession(rest, "hunyuan-live-cancel");
        CollectingHandler streamHandler = new CollectingHandler();
        CollectingHandler controlHandler = new CollectingHandler();
        WebSocketSession streamSession = connect(streamHandler);
        WebSocketSession controlSession = connect(controlHandler);
        try {
            sendRequest(streamSession, "cancel-long", "POST",
                "/v1/ai/sessions/" + sessionId + "/messages",
                Map.of("text", LONG_PROMPT));

            List<JsonNode> frames = new ArrayList<>();
            long deadline = System.nanoTime() + LIVE_TIMEOUT.toNanos();
            while (true) {
                JsonNode frame = awaitFrame(streamHandler, "cancel-long",
                    deadline, frames);
                frames.add(frame);
                if (isFinal(frame)) {
                    fail("模型在取消前已经结束: " + frames);
                }
                JsonNode event = frame.path("body");
                String type = event.path("type").asString();
                if ("llm.error".equals(type)) {
                    fail("模型返回错误: " + frames);
                }
                if ("llm.text.delta".equals(type)) {
                    break;
                }
            }

            sendRequest(controlSession, "busy-1", "POST",
                "/v1/ai/sessions/" + sessionId + "/messages",
                Map.of("text", "并发消息"));
            List<JsonNode> busyFrames = awaitFrames(controlHandler, "busy-1", 409);
            assertChannelError(busyFrames, "AGENT_BUSY");

            RestClientResponseException deleteBusy = assertThrows(
                RestClientResponseException.class,
                () -> rest.delete()
                    .uri("/v1/ai/sessions/{id}", sessionId)
                    .retrieve()
                    .toBodilessEntity());
            assertEquals(409, deleteBusy.getStatusCode().value());

            sendRequest(controlSession, "cancel-1", "PUT",
                "/v1/ai/sessions/" + sessionId, Map.of("cancel", true));
            awaitFrames(controlHandler, "cancel-1", 200);

            awaitFinal(streamHandler, "cancel-long", frames, 200);
            List<JsonNode> events = events(frames);
            assertNoError(events);
            String partial = textContent(events);
            assertFalse(partial.isBlank(),
                () -> "取消前没有收到任何文本: " + events);
            log.info("[LIVE-E2E][CANCEL] sessionId={}, partialLength={}",
                sessionId, partial.length());

            JsonNode state = getState(rest, sessionId);
            assertEquals("STOPPED", state.path("stop_reason").asString());
            assertTrue(pendingMissing(state));
            JsonNode messages = getMessages(rest, sessionId);
            assertTrue(hasInterruptedAssistant(messages),
                () -> "没有保存带中断标记的部分回复: " + messages);
        } finally {
            controlSession.close(CloseStatus.NORMAL);
            streamSession.close(CloseStatus.NORMAL);
        }
    }

    @Test
    @Order(5)
    @DisplayName("会话 CRUD、参数校验与非法状态错误")
    void validatesSessionAndChannelRequests() throws Exception {
        RestClient rest = rest();
        String sessionId = createSession(rest, "hunyuan-live-validation");

        JsonNode fetched = rest.get()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .retrieve()
            .body(JsonNode.class);
        assertNotNull(fetched);
        assertEquals("hunyuan-live-validation", fetched.path("title").asString());

        JsonNode listed = rest.get()
            .uri("/v1/ai/sessions?offset=1&limit=100")
            .retrieve()
            .body(JsonNode.class);
        assertNotNull(listed);
        assertTrue(listed.path("total").asLong() >= 1);
        assertTrue(containsSession(listed.path("items"), sessionId),
            () -> "会话列表缺少新会话: " + listed);

        CollectingHandler handler = new CollectingHandler();
        WebSocketSession session = connect(handler);
        try {
            List<JsonNode> emptyText = awaitFrames(session, handler,
                "invalid-text", 400,
                "/v1/ai/sessions/" + sessionId + "/messages",
                Map.of("text", "   "));
            assertChannelError(emptyText, "INVALID_ARGUMENT");

            Map<String, Object> nullDecisions = new LinkedHashMap<>();
            nullDecisions.put("question_id", "q");
            nullDecisions.put("decisions", null);
            List<JsonNode> nullDecisionFrames = awaitStateFrames(session, handler,
                "invalid-decisions", 400, sessionId, Map.of("approval", nullDecisions));
            assertChannelError(nullDecisionFrames, "INVALID_ARGUMENT");

            List<JsonNode> idleDecision = awaitStateFrames(session, handler,
                "idle-decision", 409, sessionId, Map.of("approval", decisionsBody("q", List.of())));
            assertChannelError(idleDecision, "NOT_WAITING_APPROVAL");

            List<JsonNode> missingSession = awaitFrames(session, handler,
                "missing-session", 404,
                "/v1/ai/sessions/missing-session/messages",
                Map.of("text", "你好"));
            assertChannelError(missingSession, "SESSION_NOT_FOUND");

            sendRequest(session, "cancel-idle", "PUT",
                "/v1/ai/sessions/" + sessionId, Map.of("cancel", true));
            List<JsonNode> cancelFrames = awaitFrames(handler, "cancel-idle", 200);
            assertEquals(sessionId, cancelFrames.get(0).path("body").path("id").asString());

            JsonNode idleState = getState(rest, sessionId);
            assertEquals("IDLE", idleState.path("status").asString());
            assertTrue(idleState.path("stop_reason").isNull()
                || idleState.path("stop_reason").isMissingNode());
        } finally {
            session.close(CloseStatus.NORMAL);
        }

        var deleted = rest.delete()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .retrieve()
            .toBodilessEntity();
        assertEquals(204, deleted.getStatusCode().value());

        RestClientResponseException missing = assertThrows(
            RestClientResponseException.class,
            () -> rest.get().uri("/v1/ai/sessions/{id}", sessionId)
                .retrieve()
                .body(JsonNode.class));
        assertEquals(404, missing.getStatusCode().value());
        log.info("[LIVE-E2E][VALIDATION] verified sessionId={}", sessionId);
    }

    private JsonNode toolApprovalPayload(WebSocketSession session,
                                         CollectingHandler handler,
                                         String sessionId,
                                         String requestId) throws Exception {
        sendRequest(session, requestId, "POST",
            "/v1/ai/sessions/" + sessionId + "/messages",
            Map.of("text", TOOL_PROMPT));
        List<JsonNode> events = events(awaitFrames(handler, requestId, 200));
        assertNoError(events);
        assertNotNull(findEvent(events, "llm.tool_call"),
            () -> "模型没有触发工具调用: " + events);
        JsonNode approval = findEvent(events, "llm.approval_required");
        assertNotNull(approval, () -> "模型没有进入等待审批: " + events);
        return approval.path("payload");
    }

    private static List<Map<String, Object>> decisions(JsonNode approvalPayload,
                                                       boolean approved,
                                                       String message) {
        List<Map<String, Object>> decisions = new ArrayList<>();
        for (JsonNode call : approvalPayload.path("tool_calls")) {
            decisions.add(Map.of(
                "tool_call_id", call.path("key").asString(),
                "approved", approved,
                "message", message));
        }
        assertFalse(decisions.isEmpty(),
            () -> "审批事件缺少工具调用: " + approvalPayload);
        return decisions;
    }

    private static Map<String, Object> decisionsBody(String questionId,
                                                      List<Map<String, Object>> decisions) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("question_id", questionId);
        body.put("decisions", decisions);
        return body;
    }

    private RestClient rest() {
        return RestClient.builder()
            .baseUrl("http://127.0.0.1:" + port)
            .build();
    }

    private String createSession(RestClient rest, String title) {
        JsonNode created = rest.post()
            .uri("/v1/ai/sessions")
            .contentType(MediaType.APPLICATION_JSON)
            .body(Map.of("title", title))
            .retrieve()
            .body(JsonNode.class);
        assertNotNull(created);
        String sessionId = created.path("id").asString();
        assertFalse(sessionId.isBlank());
        return sessionId;
    }

    private static JsonNode getState(RestClient rest, String sessionId) {
        JsonNode state = rest.get()
            .uri("/v1/ai/sessions/{id}", sessionId)
            .retrieve()
            .body(JsonNode.class);
        assertNotNull(state);
        return state;
    }

    private static JsonNode getMessages(RestClient rest, String sessionId) {
        JsonNode messages = rest.get()
            .uri("/v1/ai/sessions/{id}/messages", sessionId)
            .retrieve()
            .body(JsonNode.class);
        assertNotNull(messages);
        assertTrue(messages.isArray());
        return messages;
    }

    private static boolean pendingMissing(JsonNode state) {
        JsonNode pending = state.path("pending_approval");
        return pending.isNull() || pending.isMissingNode();
    }

    private static boolean containsSession(JsonNode items, String sessionId) {
        for (JsonNode item : items) {
            if (sessionId.equals(item.path("id").asString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMessageType(JsonNode messages, String type) {
        for (JsonNode message : messages) {
            if (type.equals(message.path("type").asString())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasInterruptedAssistant(JsonNode messages) {
        for (JsonNode message : messages) {
            if ("assistant".equals(message.path("type").asString())
                && message.path("interrupted").asBoolean(false)
                && !message.path("text").asString().isBlank()) {
                return true;
            }
        }
        return false;
    }

    private WebSocketSession connect(CollectingHandler handler) throws Exception {
        return new StandardWebSocketClient()
            .execute(handler, "ws://127.0.0.1:" + port + "/v1/channel/ai")
            .get(10, TimeUnit.SECONDS);
    }

    private static void sendRequest(WebSocketSession session, String requestId,
                                    String method, String path, Object body) throws Exception {
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("frame_type", "request");
        frame.put("request_id", requestId);
        frame.put("method", method);
        frame.put("path", path);
        frame.put("headers", Map.of());
        frame.put("body", body);
        session.sendMessage(new TextMessage(JSON.writeValueAsString(frame)));
    }

    private static List<JsonNode> awaitStateFrames(WebSocketSession session,
                                                   CollectingHandler handler,
                                                   String requestId,
                                                   int expectedStatus,
                                                   String sessionId,
                                                   Object body) throws Exception {
        sendRequest(session, requestId, "POST",
            "/v1/ai/sessions/" + sessionId + "/messages", body);
        return awaitFrames(handler, requestId, expectedStatus);
    }

    private static List<JsonNode> awaitFrames(WebSocketSession session,
                                              CollectingHandler handler,
                                              String requestId,
                                              int expectedStatus,
                                              String path,
                                              Object body) throws Exception {
        sendRequest(session, requestId, "POST", path, body);
        return awaitFrames(handler, requestId, expectedStatus);
    }

    private static List<JsonNode> awaitFrames(CollectingHandler handler,
                                              String requestId,
                                              int expectedStatus) throws Exception {
        List<JsonNode> frames = new ArrayList<>();
        awaitFinal(handler, requestId, frames, expectedStatus);
        return frames;
    }

    private static void awaitFinal(CollectingHandler handler,
                                   String requestId,
                                   List<JsonNode> frames,
                                   int expectedStatus) throws Exception {
        long deadline = System.nanoTime() + LIVE_TIMEOUT.toNanos();
        while (frames.isEmpty() || !isFinal(frames.get(frames.size() - 1))) {
            frames.add(awaitFrame(handler, requestId, deadline, frames));
        }
        JsonNode last = frames.get(frames.size() - 1);
        assertEquals(expectedStatus, last.path("headers").path("status_code").asInt(),
            () -> "响应状态不匹配: " + frames);
    }

    private static JsonNode awaitFrame(CollectingHandler handler,
                                       String requestId,
                                       long deadline,
                                       List<JsonNode> received) throws Exception {
        long remaining = deadline - System.nanoTime();
        if (remaining <= 0) {
            return fail("等待流响应超时: " + requestId + "，已收到帧: " + received);
        }
        String payload = handler.messages.poll(remaining, TimeUnit.NANOSECONDS);
        if (payload == null) {
            return fail("等待流响应超时: " + requestId + "，已收到帧: " + received);
        }
        JsonNode frame = JSON.readTree(payload);
        assertEquals(requestId, frame.path("response_id").asString(),
            () -> "响应 ID 不匹配: " + frame);
        return frame;
    }

    private static boolean isFinal(JsonNode frame) {
        return frame.path("headers").path("is_final").asBoolean(false);
    }

    private static List<JsonNode> events(List<JsonNode> frames) {
        List<JsonNode> events = new ArrayList<>();
        for (JsonNode frame : frames) {
            if (!isFinal(frame)) {
                events.add(frame.path("body"));
            }
        }
        return events;
    }

    private static JsonNode findEvent(List<JsonNode> events, String type) {
        for (JsonNode event : events) {
            if (type.equals(event.path("type").asString())) {
                return event;
            }
        }
        return null;
    }

    private static void assertNoError(List<JsonNode> events) {
        assertNull(findEvent(events, "llm.error"),
            () -> "模型返回错误事件: " + events);
    }

    private static void assertChannelError(List<JsonNode> frames, String code) {
        JsonNode body = frames.get(frames.size() - 1).path("body");
        assertEquals(code, body.path("error_code").asString(),
            () -> "错误码不匹配: " + frames);
        assertFalse(body.path("error_message").asString().isBlank(),
            () -> "缺少错误信息: " + frames);
    }

    private static String textContent(List<JsonNode> events) {
        StringBuilder text = new StringBuilder();
        for (JsonNode event : events) {
            if ("llm.text.delta".equals(event.path("type").asString())) {
                text.append(event.path("payload").path("text").asString());
            }
        }
        return text.toString();
    }

    static final class CollectingHandler extends TextWebSocketHandler {

        final BlockingQueue<String> messages = new LinkedBlockingQueue<>();

        @Override
        protected void handleTextMessage(WebSocketSession session, TextMessage message) {
            messages.add(message.getPayload());
        }
    }
}
