package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.agent.run.Action;
import cn.procsl.ping.boot.ai.agent.run.Command;
import cn.procsl.ping.boot.ai.channel.ChannelDispatcher;
import cn.procsl.ping.boot.ai.channel.ChannelExchange;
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

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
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
        when(agent.handle(any(Command.class))).thenReturn(Flux.just(
            AgentService.AgentEvent.content("hello"),
            AgentService.AgentEvent.done(result)));

        ChannelDispatcher dispatcher = dispatcher(agent);
        List<Map<String, Object>> frames = new ArrayList<>();
        dispatcher.handle(new ChannelExchange(
            new ChannelExchange.Parameters(
                "c1", "r1", "POST", "/v1/ai/sessions/s1/messages", Map.of(),
                JSON.readTree("{\"text\":\"hi\"}")),
            frames::add,
            new ChannelRequesterProxy()));

        assertEquals(3, frames.size());
        AgentService.AgentEvent first = (AgentService.AgentEvent) frames.get(0).get("body");
        assertEquals("content", first.type());
        assertEquals("hello", first.content());

        Map<String, Object> lastHeaders = (Map<String, Object>) frames.get(2).get("headers");
        assertEquals(true, lastHeaders.get("is_final"));

        ArgumentCaptor<Command> captor = ArgumentCaptor.forClass(Command.class);
        verify(agent).handle(captor.capture());
        assertEquals(Action.SEND_MESSAGE, captor.getValue().action());
        assertEquals("hi", captor.getValue().text());
    }

    @Test
    @DisplayName("审批接口提交批准决策")
    void approveDecision() {
        AgentService agent = mock(AgentService.class);
        when(agent.handle(any(Command.class))).thenReturn(Flux.empty());

        ChannelDispatcher dispatcher = dispatcher(agent);
        dispatcher.handle(new ChannelExchange(
            new ChannelExchange.Parameters(
                "c1", "r1", "POST", "/v1/ai/sessions/s1/approvals/a1", Map.of(),
                JSON.readTree("{\"approve\":true,\"message\":\"ok\",\"tool_call_id\":\"call-1\"}")),
            frame -> {
            },
            new ChannelRequesterProxy()));

        ArgumentCaptor<Command> captor = ArgumentCaptor.forClass(Command.class);
        verify(agent).handle(captor.capture());
        Command command = captor.getValue();
        assertEquals(Action.SUBMIT_TOOL_DECISION, command.action());
        assertEquals("a1", command.approvalId());
        assertEquals("call-1", command.toolCallId());
        assertTrue(command.decision().approved());
        assertEquals("ok", command.decision().message());
    }

    @Test
    @DisplayName("审批接口提交拒绝决策")
    void denyDecision() {
        AgentService agent = mock(AgentService.class);
        when(agent.handle(any(Command.class))).thenReturn(Flux.empty());

        ChannelDispatcher dispatcher = dispatcher(agent);
        dispatcher.handle(new ChannelExchange(
            new ChannelExchange.Parameters(
                "c1", "r1", "POST", "/v1/ai/sessions/s1/approvals/a1", Map.of(),
                JSON.readTree("{\"approve\":false,\"message\":\"no\",\"tool_call_id\":\"call-1\"}")),
            frame -> {
            },
            new ChannelRequesterProxy()));

        ArgumentCaptor<Command> captor = ArgumentCaptor.forClass(Command.class);
        verify(agent).handle(captor.capture());
        Command command = captor.getValue();
        assertFalse(command.decision().approved());
        assertEquals("no", command.decision().message());
    }

    private static ChannelDispatcher dispatcher(AgentService agent) {
        GenericApplicationContext context = new GenericApplicationContext();
        context.registerBean(AgentChannel.class, () -> new AgentChannel(agent));
        context.refresh();
        ChannelDispatcher dispatcher = new ChannelDispatcher(context);
        dispatcher.scanHandlers();
        return dispatcher;
    }
}
