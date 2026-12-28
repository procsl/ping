package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.Dispatcher;
import cn.procsl.ping.boot.ai.channel.Exchange;
import cn.procsl.ping.boot.ai.session.SessionRuntime;
import cn.procsl.ping.boot.ai.session.command.Command;
import cn.procsl.ping.boot.ai.session.command.Delivery;
import cn.procsl.ping.boot.ai.session.command.Message;
import cn.procsl.ping.boot.ai.session.command.SessionSpec;
import cn.procsl.ping.boot.ai.session.output.Cursor;
import cn.procsl.ping.boot.ai.session.output.HistoryPage;
import cn.procsl.ping.boot.ai.session.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.session.output.SubmissionAck;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.context.support.GenericApplicationContext;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class SessionAgentChannelTest {

    @Test
    @SuppressWarnings("unchecked")
    void dispatcherRoutesNewModelCommandsAndSnapshots() {
        SessionRuntime runtime = mock(SessionRuntime.class);
        SessionSnapshot snapshot = new SessionSnapshot("ws-s1",
            new SessionSnapshot.Metadata("WS会话", false, Instant.now(), null),
            new SessionSnapshot.Config(null, null, null, null, null, Map.of()),
            cn.procsl.ping.boot.ai.session.output.SessionState.builder("IDLE").build());
        when(runtime.create(any(SessionSpec.class))).thenReturn(snapshot);
        when(runtime.submit(eq("ws-s1"), any(Command.class))).thenReturn(SubmissionAck.started("cmd-1", "turn-1"));
        when(runtime.history(eq("ws-s1"), any(Cursor.class), eq(5)))
            .thenReturn(new HistoryPage(List.of(new TimelineEvent<>(TimelineEvent.USER_MESSAGE,
                "e1", "1", Instant.now(), new TimelineEvent.MessageBody("m1", "user", "hi", null,
                    List.of(), List.of(), List.of(), false))), "1", "1", false));

        try (GenericApplicationContext context = new GenericApplicationContext()) {
            context.getBeanFactory().registerSingleton("agentChannel", new AgentChannel(runtime));
            context.refresh();
            JsonMapper json = JsonMapper.builder()
                .propertyNamingStrategy(tools.jackson.databind.PropertyNamingStrategies.SNAKE_CASE).build();
            Dispatcher dispatcher = new Dispatcher(context, json);
            dispatcher.scanHandlers();

            List<Map<String, Object>> frames = new ArrayList<>();
            dispatcher.handle(exchange(json, "r1", "POST", "/v1/ai/sessions", "{\"title\":\"WS会话\"}", frames));
            assertEquals(1, frames.size());
            Map<String, Object> createFrame = frames.get(0);
            assertStatus(createFrame, 200);
            assertEquals("ws-s1", ((SessionSnapshot) createFrame.get("body")).sessionId());

            dispatcher.handle(exchange(json, "r2", "POST", "/v1/ai/sessions/ws-s1/commands",
                "{\"type\":\"message\",\"text\":\"hi\",\"delivery\":\"queue\"}", frames));
            assertStatus(frames.get(1), 200);
            ArgumentCaptor<Command> captor = ArgumentCaptor.forClass(Command.class);
            verify(runtime).submit(eq("ws-s1"), captor.capture());
            Message message = assertInstanceOf(Message.class, captor.getValue());
            assertEquals("hi", message.text());
            assertEquals(Delivery.QUEUE, message.delivery());

            dispatcher.handle(exchange(json, "r3", "GET", "/v1/ai/sessions/ws-s1/history?limit=5", null, frames));
            assertStatus(frames.get(2), 200);
            assertEquals(1, ((HistoryPage) frames.get(2).get("body")).items().size());
        }
    }

    private static Exchange exchange(JsonMapper json, String requestId, String method, String path,
                                     String body, List<Map<String, Object>> frames) {
        var node = body == null ? null : json.readTree(body);
        return new Exchange(new Exchange.Parameters("c", requestId, method, path, Map.of(), node),
            frames::add, null);
    }

    private static void assertStatus(Map<String, Object> frame, int expected) {
        Map<String, Object> headers = (Map<String, Object>) frame.get("headers");
        assertEquals(expected, ((Number) headers.get("status_code")).intValue());
    }
}
