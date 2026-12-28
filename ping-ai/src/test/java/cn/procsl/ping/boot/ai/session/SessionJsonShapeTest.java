package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.session.command.Command;
import cn.procsl.ping.boot.ai.session.command.Message;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(classes = AgentApplication.class, webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {"spring.datasource.url=jdbc:h2:mem:json-shape;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"})
class SessionJsonShapeTest {

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() { };

    @Autowired
    private SessionRuntime runtime;

    @Autowired
    private JsonMapper json;

    @Test
    void snapshotCommandAndTimelineSerializeWithExpectedSnakeCaseKeys() {
        var snapshot = runtime.create(cn.procsl.ping.boot.ai.session.command.SessionSpec.of("形状测试"));
        Map<String, Object> snap = json.readValue(json.writeValueAsString(snapshot), MAP);
        assertEquals(snapshot.sessionId(), snap.get("session_id"));
        assertEquals("形状测试", ((Map<?, ?>) snap.get("metadata")).get("title"));
        Map<?, ?> state = (Map<?, ?>) snap.get("state");
        assertEquals("IDLE", state.get("type"));
        assertEquals(Boolean.FALSE, state.get("queue_paused"));
        assertTrue(state.containsKey("queue"));

        Command cmd = json.readValue("{\"type\":\"message\",\"text\":\"hi\",\"delivery\":\"queue\",\"command_id\":\"c9\"}",
            Command.class);
        assertInstanceOf(Message.class, cmd);
        Map<String, Object> cmdJson = json.readValue(json.writeValueAsString(cmd), MAP);
        assertEquals("message", cmdJson.get("type"));
        assertEquals("c9", cmdJson.get("command_id"));

        TimelineEvent<?> msg = new TimelineEvent<>(TimelineEvent.ASSISTANT_MESSAGE, "e1", "12", java.time.Instant.now(),
            new TimelineEvent.MessageBody("m1", "assistant", "文本", "想",
                List.of(new TimelineEvent.ToolCallItem("t1", "sh", "{}")),
                List.of(new TimelineEvent.ToolResultItem("t1", "sh", "ok", true)), List.of("f1"), false));
        Map<String, Object> ev = json.readValue(json.writeValueAsString(msg), MAP);
        assertEquals("message.assistant", ev.get("type"));
        assertEquals("12", ev.get("cursor"));
        Map<?, ?> body = (Map<?, ?>) ev.get("body");
        assertEquals("m1", body.get("message_id"));
        assertEquals("f1", ((List<?>) body.get("file_ids")).get(0));
        Map<?, ?> tr = (Map<?, ?>) ((List<?>) body.get("tool_results")).get(0);
        assertEquals(true, tr.get("is_error"));

        Map<String, Object> cfgCmd = json.readValue(json.writeValueAsString(
            new cn.procsl.ping.boot.ai.session.command.Configure("新题", null, Map.of(), List.of())), MAP);
        Command parsedCfg = json.readValue(json.writeValueAsString(cfgCmd), Command.class);
        assertInstanceOf(cn.procsl.ping.boot.ai.session.command.Configure.class, parsedCfg);
    }
}
