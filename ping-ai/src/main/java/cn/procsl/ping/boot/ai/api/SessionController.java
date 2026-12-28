package cn.procsl.ping.boot.ai.api;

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
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

@RestController
@RequestMapping("/v1/ai/sessions")
public class SessionController {

    private final SessionRuntime sessions;

    public SessionController(SessionRuntime sessions) {
        this.sessions = sessions;
    }

    @GetMapping
    public SessionPage findSessions(@RequestParam(defaultValue = "1") int offset,
                                    @RequestParam(defaultValue = "20") int limit) {
        return sessions.list(offset, limit);
    }

    @PostMapping
    public ResponseEntity<SessionSnapshot> createSession(@RequestBody(required = false) SessionSpec body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(sessions.create(body));
    }

    @GetMapping("/{sessionId}")
    public SessionSnapshot findSession(@PathVariable String sessionId) {
        return sessions.snapshot(sessionId);
    }

    @PutMapping("/{sessionId}")
    public SessionSnapshot updateSession(@PathVariable String sessionId,
                                         @RequestBody(required = false) Configure body) {
        Configure command = body == null ? new Configure(null, null, null, null, null) : body;
        sessions.update(sessionId, command);
        return sessions.snapshot(sessionId);
    }

    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSession(@PathVariable String sessionId) {
        sessions.delete(sessionId);
    }

    @GetMapping("/{sessionId}/history")
    public HistoryPage history(@PathVariable String sessionId,
                               @RequestParam(value = "cursor", required = false) String cursor,
                               @RequestParam(value = "limit", defaultValue = "200") int limit,
                               @RequestParam(value = "direction", defaultValue = "forward") String direction) {
        Cursor pageCursor = "backward".equalsIgnoreCase(direction) ? Cursor.backward(cursor) : Cursor.forward(cursor);
        return sessions.history(sessionId, pageCursor, limit);
    }

    @PostMapping("/{sessionId}/commands")
    public SubmissionAck submitCommand(@PathVariable String sessionId, @RequestBody Command command) {
        return sessions.submit(sessionId, command);
    }

    @GetMapping(value = "/{sessionId}/stream", produces = "text/event-stream;charset=UTF-8")
    public Flux<ServerSentEvent<TimelineEvent<?>>> stream(@PathVariable String sessionId,
                                                          @RequestParam(value = "cursor", required = false) String cursor) {
        return sessions.stream(sessionId, cursor)
            .map(event -> ServerSentEvent.<TimelineEvent<?>>builder(event).event(event.type()).build());
    }
}
