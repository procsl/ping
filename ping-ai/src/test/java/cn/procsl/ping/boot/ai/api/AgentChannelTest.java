package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;

import cn.procsl.ping.boot.ai.channel.Dispatcher;
import cn.procsl.ping.boot.ai.channel.Exchange;
import cn.procsl.ping.boot.ai.channel.Requester;
import cn.procsl.ping.boot.ai.channel.RequesterProxy;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.core.TestToolProvider;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.AssistantMessage.ToolCall;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.context.support.GenericApplicationContext;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.PropertyNamingStrategies;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Agent 通道接口")
class AgentChannelTest {

    private static final JsonMapper JSON = JsonMapper.builder()
        .propertyNamingStrategy(PropertyNamingStrategies.SNAKE_CASE)
        .build();

    @Test
    @DisplayName("发送消息暂停后通过 decisions 通道恢复并流式返回结果")
    void streamsApprovalRoundTrip() {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
        org.springframework.ai.session.SessionService sessions = DefaultSessionService.builder()
            .sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "sampleTool", "{}"));
        model.then(text("时间已获取"));
        SessionManager agent = TestSessionManagers.create(model, sessions, repository, turns, manager(), List.of(TestToolProvider.provider()));

        List<Map<String, Object>> pausedFrames = new CopyOnWriteArrayList<>();
        Dispatcher dispatcher = dispatcher(new AgentChannel(agent));
        Requester requester = new ApprovalRequester(new CopyOnWriteArrayList<>());

        dispatcher.handle(new Exchange(
            new Exchange.Parameters("ws-1", "request-1", "POST",
                "/v1/ai/sessions/1/messages", Map.of(),
                JSON.readTree("{\"text\":\"现在几点\"}")),
            pausedFrames::add, requester));

        assertEquals(3, pausedFrames.size());
        assertEquals("llm.tool_call", ((StreamEvent) pausedFrames.get(0).get("body")).type());
        StreamEvent approval = (StreamEvent) pausedFrames.get(1).get("body");
        assertEquals("llm.approval_required", approval.type());
        String questionId = (String) approval.payload().get("question_id");
        assertEquals(true, headers(pausedFrames.get(2)).get("is_final"));
        assertEquals(StopReason.REQUIRES_ACTION, turns.status("1").stopReason());

        List<Map<String, Object>> resumedFrames = new CopyOnWriteArrayList<>();
        dispatcher.handle(new Exchange(
            new Exchange.Parameters("ws-1", "request-2", "POST",
                "/v1/ai/sessions/1/messages", Map.of(),
                JSON.readTree("""
                    {
                      "approval": {
                        "question_id": "%s",
                        "decisions": [
                          {"tool_call_id": "call-1", "approved": true, "message": ""}
                        ]
                      }
                    }
                    """.formatted(questionId))),
            resumedFrames::add, requester));

        assertEquals(4, resumedFrames.size(), () -> String.valueOf(resumedFrames));
        StreamEvent textEvent = (StreamEvent) resumedFrames.get(1).get("body");
        assertEquals("llm.text.delta", textEvent.type());
        assertEquals("时间已获取", textEvent.payload().get("text"));
        assertEquals(true, headers(resumedFrames.get(3)).get("is_final"));
        assertEquals(StopReason.END_TURN, turns.status("1").stopReason());
        assertTrue(sessions.getActiveMessages("1").stream()
            .anyMatch(message -> message.getMessageType() == MessageType.TOOL));
    }

    @Test
    @DisplayName("取消运行中的会话")
    void cancelsRunningSession() throws Exception {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
        org.springframework.ai.session.SessionService sessions = DefaultSessionService.builder()
            .sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(Flux.never());
        SessionManager agent = TestSessionManagers.create(model, sessions, repository, turns, manager(), List.of(TestToolProvider.provider()));
        Dispatcher dispatcher = dispatcher(new AgentChannel(agent));
        List<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
        List<Map<String, Object>> cancelFrames = new CopyOnWriteArrayList<>();
        Requester requester = new ApprovalRequester(new CopyOnWriteArrayList<>());

        FutureTask<Void> running = new FutureTask<>(() -> {
            dispatcher.handle(new Exchange(
                new Exchange.Parameters("ws-1", "request-1", "POST",
                    "/v1/ai/sessions/1/messages", Map.of(),
                    JSON.readTree("{\"text\":\"在吗\"}")),
                frames::add, requester));
            return null;
        });
        Thread.ofVirtual().start(running);
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (!turns.status("1").isRunning() && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertTrue(turns.status("1").isRunning());

        dispatcher.handle(new Exchange(
            new Exchange.Parameters("ws-1", "request-2", "PUT",
                "/v1/ai/sessions/1", Map.of(), JSON.readTree("{\"cancel\":true}")),
            cancelFrames::add, requester));

        assertFalse(turns.status("1").isRunning());
        assertEquals(StopReason.STOPPED, turns.status("1").stopReason());
        assertEquals(1, cancelFrames.size());
        assertEquals(true, headers(cancelFrames.get(0)).get("is_final"));
        assertEquals("STOPPED",
            ((cn.procsl.ping.boot.ai.session.SessionManager.SessionView)
                cancelFrames.get(0).get("body")).stopReason());
        running.get(5, TimeUnit.SECONDS);
        assertTrue(frames.stream().anyMatch(frame ->
            Boolean.TRUE.equals(headers(frame).get("is_final"))));
    }

    @Test
    @DisplayName("运行中发送消息自动进入队列，不再走新回合 chat")
    void runningSendMessageAutoQueues() {
        SessionManager sessions = org.mockito.Mockito.mock(SessionManager.class);
        org.mockito.Mockito.when(sessions.send(org.mockito.ArgumentMatchers.eq("1"),
                org.mockito.ArgumentMatchers.any()))
            .thenReturn(Flux.just(StreamEvent.of(
                cn.procsl.ping.boot.ai.session.SessionManager.MESSAGE_QUEUED,
                Map.of("status", "queued"))));
        AgentChannel channel = new AgentChannel(sessions);
        Dispatcher dispatcher = dispatcher(channel);

        List<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
        dispatcher.handle(new Exchange(
            new Exchange.Parameters("ws-1", "msg-queue-1", "POST",
                "/v1/ai/sessions/1/messages", Map.of(), JSON.readTree("{\"text\":\"排队吧\"}")),
            frames::add, null));

        assertEquals(2, frames.size());
        StreamEvent event = (StreamEvent) frames.get(0).get("body");
        assertEquals(cn.procsl.ping.boot.ai.session.SessionManager.MESSAGE_QUEUED, event.type());
        assertEquals("queued", event.payload().get("status"));
        assertEquals(true, headers(frames.get(1)).get("is_final"));
        org.mockito.ArgumentCaptor<cn.procsl.ping.boot.ai.session.SessionManager.SendCommand> captor =
            org.mockito.ArgumentCaptor.forClass(
                cn.procsl.ping.boot.ai.session.SessionManager.SendCommand.class);
        org.mockito.Mockito.verify(sessions).send(
            org.mockito.ArgumentMatchers.eq("1"), captor.capture());
        assertEquals("排队吧", captor.getValue().text());
    }

    @Test
    @DisplayName("旧 /resume 与 /branch 与 /inbox 通道已移除")
    void legacySplitRoutesAreGone() {
        SessionManager sessions = org.mockito.Mockito.mock(SessionManager.class);
        Dispatcher dispatcher = dispatcher(new AgentChannel(sessions));

        for (String path : List.of("/v1/ai/sessions/1/resume", "/v1/ai/sessions/1/branch",
                "/v1/ai/sessions/1/inbox", "/v1/ai/sessions/1/decisions",
                "/v1/ai/sessions/1/cancel", "/v1/ai/sessions/1/rewind",
                "/v1/ai/sessions/1/title/generate")) {
            List<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
            dispatcher.handle(new Exchange(
                new Exchange.Parameters("ws-1", "gone", "POST", path, Map.of(), JSON.readTree("{}")),
                frames::add, null));
            assertEquals(404, headers(frames.get(0)).get("status_code"));
        }
        for (String method : List.of("GET", "PATCH")) {
            List<Map<String, Object>> stateFrames = new CopyOnWriteArrayList<>();
            dispatcher.handle(new Exchange(
                new Exchange.Parameters("ws-1", "gone-state", method,
                    "/v1/ai/sessions/1/state", Map.of(), JSON.readTree("{}")),
                stateFrames::add, null));
            assertEquals(404, headers(stateFrames.get(0)).get("status_code"));
        }
    }

    private static ToolCallingManager manager() {
        return ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) -> true)
            .maxTotalToolCalls(5)
            .build();
    }

    private static Map<?, ?> headers(Map<String, Object> frame) {
        return (Map<?, ?>) frame.get("headers");
    }

    private static Dispatcher dispatcher(AgentChannel channel) {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(RequesterProxy.class);
        context.registerBean(AgentChannel.class, () -> channel);
        context.refresh();
        Dispatcher dispatcher = new Dispatcher(context, JSON);
        dispatcher.scanHandlers();
        return dispatcher;
    }

    private static ChatResponse text(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ChatResponse toolCall(String id, String name, String arguments) {
        AssistantMessage message = AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new ToolCall(id, "function", name, arguments)))
            .build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    private record Approval(String path, JsonNode body) {
    }

    private static final class ApprovalRequester implements Requester {

        private final List<Approval> approvals;

        private ApprovalRequester(List<Approval> approvals) {
            this.approvals = approvals;
        }

        @Override
        public JsonNode request(String method, String path, Object body) {
            approvals.add(new Approval(path, JSON.valueToTree(body)));
            return JSON.valueToTree(Map.of("action", "approve", "message", ""));
        }

        @Override
        public JsonNode request(String method, String path, Object body,
                                Map<String, String> headers) {
            return request(method, path, body);
        }

        @Override
        public JsonNode request(String method, String path, Object body,
                                Map<String, String> headers, Duration timeout) {
            return request(method, path, body);
        }
    }

    private static final class ScriptedChatModel implements ChatModel {

        private final Deque<Flux<ChatResponse>> streams = new ArrayDeque<>();

        void then(ChatResponse... responses) {
            streams.add(Flux.just(responses));
        }

        void then(Flux<ChatResponse> stream) {
            streams.add(stream);
        }

        @Override
        public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException("测试模型只支持流式调用");
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            Flux<ChatResponse> stream = streams.poll();
            if (stream == null) {
                throw new IllegalStateException("没有预置的模型响应");
            }
            return stream;
        }
    }
}
