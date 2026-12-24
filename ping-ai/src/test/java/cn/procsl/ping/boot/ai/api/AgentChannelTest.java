package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.ChannelDispatcher;
import cn.procsl.ping.boot.ai.channel.ChannelExchange;
import cn.procsl.ping.boot.ai.channel.ChannelRequester;
import cn.procsl.ping.boot.ai.channel.ChannelRequesterProxy;
import cn.procsl.ping.boot.ai.core.AgentEvent;
import cn.procsl.ping.boot.ai.core.AgentService;
import cn.procsl.ping.boot.ai.core.AgentSessionService;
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

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @DisplayName("发送消息时向客户端请求工具审批并流式返回两轮结果")
    void streamsApprovalRoundTrip() {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
        org.springframework.ai.session.SessionService sessions = DefaultSessionService.builder()
            .sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        ScriptedChatModel model = new ScriptedChatModel();
        model.then(toolCall("call-1", "getCurrentTime", "{}"));
        model.then(text("时间已获取"));
        AgentSessionService agent = new AgentService(model, sessions, turns, manager(), List.of());

        List<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
        List<Approval> approvals = new CopyOnWriteArrayList<>();
        ChannelRequester requester = new ApprovalRequester(approvals);
        ChannelDispatcher dispatcher = dispatcher(new AgentChannel(agent));

        dispatcher.handle(new ChannelExchange(
            new ChannelExchange.Parameters("ws-1", "request-1", "POST",
                "/v1/ai/sessions/1/messages", Map.of(),
                JSON.readTree("{\"text\":\"现在几点\"}")),
            frames::add, requester));

        assertEquals(5, frames.size());
        AgentEvent textEvent = (AgentEvent) frames.get(2).get("body");
        assertEquals("llm.text.delta", textEvent.type());
        assertEquals("时间已获取", textEvent.payload().get("text"));
        assertEquals(true, headers(frames.get(4)).get("is_final"));
        assertEquals(1, approvals.size());
        assertEquals("/v1/ai/client/approvals", approvals.get(0).path());
        assertEquals("call-1", approvals.get(0).body().path("tool_call_id").asString());
        assertEquals("getCurrentTime", approvals.get(0).body().path("name").asString());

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
        AgentSessionService agent = new AgentService(model, sessions, turns, manager(), List.of());
        ChannelDispatcher dispatcher = dispatcher(new AgentChannel(agent));
        List<Map<String, Object>> frames = new CopyOnWriteArrayList<>();
        List<Map<String, Object>> cancelFrames = new CopyOnWriteArrayList<>();
        ApprovalRequester requester = new ApprovalRequester(new CopyOnWriteArrayList<>());

        FutureTask<Void> running = new FutureTask<>(() -> {
            dispatcher.handle(new ChannelExchange(
                new ChannelExchange.Parameters("ws-1", "request-1", "POST",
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

        dispatcher.handle(new ChannelExchange(
            new ChannelExchange.Parameters("ws-1", "request-2", "POST",
                "/v1/ai/sessions/1/cancel", Map.of(), null),
            cancelFrames::add, requester));

        assertFalse(turns.status("1").isRunning());
        assertEquals(StopReason.STOPPED, turns.status("1").stopReason());
        assertEquals(true, headers(cancelFrames.get(0)).get("is_final"));
        running.get(5, TimeUnit.SECONDS);
        assertTrue(frames.stream().anyMatch(frame ->
            Boolean.TRUE.equals(headers(frame).get("is_final"))));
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

    private static ChannelDispatcher dispatcher(AgentChannel channel) {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(ChannelRequesterProxy.class);
        context.registerBean(AgentChannel.class, () -> channel);
        context.refresh();
        ChannelDispatcher dispatcher = new ChannelDispatcher(context);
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

    private static final class ApprovalRequester implements ChannelRequester {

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
