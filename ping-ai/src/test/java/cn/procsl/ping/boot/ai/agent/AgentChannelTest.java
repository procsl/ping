package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.channel.ChannelDispatcher;
import cn.procsl.ping.boot.ai.channel.ChannelExchange;
import cn.procsl.ping.boot.ai.channel.ChannelRequester;
import cn.procsl.ping.boot.ai.channel.ChannelRequesterProxy;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.GenericApplicationContext;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@DisplayName("Agent channel")
class AgentChannelTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    @DisplayName("按 session_id 和 text 流式返回 AgentEvent")
    @SuppressWarnings("unchecked")
    void chatStreamsEvents() {
        AgentService agent = mock(AgentService.class);
        AgentService.AgentResult result = new AgentService.AgentResult(
            "hello", "thinking", List.of(), null, "stop");
        when(agent.stream(eq("s1"), eq("hi"), any(AgentService.ToolConfirmation.class)))
            .thenReturn(Flux.just(
            AgentService.AgentEvent.content("hello"),
            AgentService.AgentEvent.done(result)));

        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(AgentChannel.class, () -> new AgentChannel(agent));
        context.refresh();
        ChannelDispatcher dispatcher = new ChannelDispatcher(context);
        dispatcher.scanHandlers();

        List<Map<String, Object>> frames = new ArrayList<>();
        ChannelExchange exchange = new ChannelExchange(
            new ChannelExchange.Parameters(
                "c1", "r1", "POST", "/v1/ai/sessions/s1/messages", Map.of(),
                JSON.readTree("{\"text\":\"hi\"}")),
            frames::add,
            new ChannelRequesterProxy());

        dispatcher.handle(exchange);

        assertEquals(3, frames.size());
        AgentService.AgentEvent first =
            (AgentService.AgentEvent) frames.get(0).get("body");
        assertEquals("content", first.type());
        assertEquals("hello", first.content());

        Map<String, Object> lastHeaders =
            (Map<String, Object>) frames.get(2).get("headers");
        assertEquals(true, lastHeaders.get("is_final"));
        verify(agent).stream(eq("s1"), eq("hi"), any(AgentService.ToolConfirmation.class));
    }

    @Test
    @DisplayName("工具确认走 /v1/ai/client/approvals，并解析 action 和 message")
    @SuppressWarnings("unchecked")
    void approvalDecision() {
        AgentService agent = mock(AgentService.class);
        ChannelRequester requester = mock(ChannelRequester.class);
        when(requester.request(eq("POST"), eq("/v1/ai/client/approvals"),
            any(Object.class)))
            .thenReturn(JSON.readTree("{\"action\":\"approve\",\"message\":\"ok\"}"));

        AtomicReference<AgentService.ToolDecision> decision = new AtomicReference<>();
        when(agent.stream(eq("s1"), eq("hi"), any(AgentService.ToolConfirmation.class)))
            .thenAnswer(invocation -> {
                AgentService.ToolConfirmation confirm = invocation.getArgument(2);
                decision.set(confirm.confirm("call-1", "getCurrentTime", "{}"));
                return Flux.just(AgentService.AgentEvent.content("done"));
            });

        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(AgentChannel.class, () -> new AgentChannel(agent));
        context.refresh();
        ChannelDispatcher dispatcher = new ChannelDispatcher(context);
        dispatcher.scanHandlers();

        ChannelExchange exchange = new ChannelExchange(
            new ChannelExchange.Parameters(
                "c1", "r1", "POST", "/v1/ai/sessions/s1/messages", Map.of(),
                JSON.readTree("{\"text\":\"hi\"}")),
            frame -> {
            },
            requester);

        dispatcher.handle(exchange);

        assertTrue(decision.get().approved());
        assertEquals("ok", decision.get().message());

        ArgumentCaptor<Object> body = ArgumentCaptor.forClass(Object.class);
        verify(requester).request(eq("POST"), eq("/v1/ai/client/approvals"),
            body.capture());
        Map<String, Object> payload = (Map<String, Object>) body.getValue();
        assertEquals("call-1", payload.get("tool_call_id"));
        assertEquals("getCurrentTime", payload.get("name"));
    }

    @Test
    @DisplayName("拒绝时解析 action=deny 和 message")
    void denyDecision() {
        AgentService agent = mock(AgentService.class);
        ChannelRequester requester = mock(ChannelRequester.class);
        when(requester.request(eq("POST"), eq("/v1/ai/client/approvals"),
            any(Object.class)))
            .thenReturn(JSON.readTree("{\"action\":\"deny\",\"message\":\"no\"}"));

        AtomicReference<AgentService.ToolDecision> decision = new AtomicReference<>();
        when(agent.stream(eq("s1"), eq("hi"), any(AgentService.ToolConfirmation.class)))
            .thenAnswer(invocation -> {
                AgentService.ToolConfirmation confirm = invocation.getArgument(2);
                decision.set(confirm.confirm("call-1", "getCurrentTime", "{}"));
                return Flux.just(AgentService.AgentEvent.content("done"));
            });

        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(AgentChannel.class, () -> new AgentChannel(agent));
        context.refresh();
        ChannelDispatcher dispatcher = new ChannelDispatcher(context);
        dispatcher.scanHandlers();

        dispatcher.handle(new ChannelExchange(
            new ChannelExchange.Parameters(
                "c1", "r1", "POST", "/v1/ai/sessions/s1/messages", Map.of(),
                JSON.readTree("{\"text\":\"hi\"}")),
            frame -> {
            },
            requester));

        assertTrue(!decision.get().approved());
        assertEquals("no", decision.get().message());
    }
}
