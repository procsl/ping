package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.channel.PathVariable;
import cn.procsl.ping.boot.ai.channel.QueryParam;
import cn.procsl.ping.boot.ai.session.SessionRuntime;
import cn.procsl.ping.boot.ai.session.command.Command;
import cn.procsl.ping.boot.ai.session.command.Configure;
import cn.procsl.ping.boot.ai.session.command.SessionSpec;
import cn.procsl.ping.boot.ai.session.output.Cursor;
import cn.procsl.ping.boot.ai.session.output.HistoryPage;
import cn.procsl.ping.boot.ai.session.output.SessionPage;
import cn.procsl.ping.boot.ai.session.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.session.output.SubmissionAck;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

@Component
public class AgentChannel {

    private final SessionRuntime sessions;

    public AgentChannel(SessionRuntime sessions) {
        this.sessions = sessions;
    }

    @Mapping("/v1/ai/sessions")
    public SessionPage findSessions(@QueryParam(value = "offset", defaultValue = "1") int offset,
                                    @QueryParam(value = "limit", defaultValue = "20") int limit) {
        return sessions.list(offset, limit);
    }

    @Mapping(value = "/v1/ai/sessions", method = "POST")
    public SessionSnapshot createSession(SessionSpec body) {
        return sessions.create(body);
    }

    @Mapping("/v1/ai/sessions/{sessionId}")
    public SessionSnapshot findSession(@PathVariable("sessionId") String sessionId) {
        return sessions.snapshot(sessionId);
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}", method = "PUT")
    public SessionSnapshot updateSession(@PathVariable("sessionId") String sessionId, Configure body) {
        Configure command = body == null ? new Configure(null, null, null, null, null) : body;
        sessions.update(sessionId, command);
        return sessions.snapshot(sessionId);
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}", method = "DELETE")
    public void deleteSession(@PathVariable("sessionId") String sessionId) {
        sessions.delete(sessionId);
    }

    @Mapping("/v1/ai/sessions/{sessionId}/history")
    public HistoryPage history(@PathVariable("sessionId") String sessionId,
                               @QueryParam("cursor") String cursor,
                               @QueryParam(value = "limit", defaultValue = "200") int limit,
                               @QueryParam(value = "direction", defaultValue = "forward") String direction) {
        Cursor pageCursor = "backward".equalsIgnoreCase(direction) ? Cursor.backward(cursor) : Cursor.forward(cursor);
        return sessions.history(sessionId, pageCursor, limit);
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}/commands", method = "POST")
    public SubmissionAck submitCommand(@PathVariable("sessionId") String sessionId, Command command) {
        return sessions.submit(sessionId, command);
    }

    @Mapping("/v1/ai/sessions/{sessionId}/stream")
    public Flux<TimelineEvent<?>> stream(@PathVariable("sessionId") String sessionId,
                                        @QueryParam("cursor") String cursor) {
        return sessions.stream(sessionId, cursor);
    }
}
