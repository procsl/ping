package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.api.dto.SessionApiParser;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.ChatRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.CreateSessionRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.MessageOrderRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.MessageStatusRequest;
import cn.procsl.ping.boot.ai.session.MessageView;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionPage;
import cn.procsl.ping.boot.ai.session.SessionView;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

import java.util.List;

@RestController
@RequestMapping("/v1/ai/sessions")
public class SessionController {

    private final SessionManager sessions;

    public SessionController(SessionManager sessions) {
        this.sessions = sessions;
    }

    @GetMapping
    public SessionPage findSessions(@RequestParam(defaultValue = "1") int offset,
                                    @RequestParam(defaultValue = "20") int limit) {
        return sessions.findSessionPage(offset, limit);
    }

    @PostMapping
    public ResponseEntity<SessionView> createSession(
        @RequestBody(required = false) CreateSessionRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED)
            .body(sessions.createSessionView(SessionApiParser.toCreateCommand(body)));
    }

    @GetMapping("/{sessionId}")
    public SessionView findSession(@PathVariable String sessionId,
                                   @RequestParam(value = "projection", required = false) String projection) {
        return sessions.findSessionView(sessionId, "runtime".equals(projection));
    }

    @PutMapping("/{sessionId}")
    public SessionView updateSession(@PathVariable String sessionId,
                                     @RequestBody(required = false) JsonNode body) {
        return sessions.updateSessionView(sessionId, SessionApiParser.toUpdateCommand(body));
    }

    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSession(@PathVariable String sessionId) {
        sessions.deleteSession(sessionId);
    }

    @GetMapping("/{sessionId}/messages")
    public List<MessageView> findMessages(@PathVariable String sessionId,
                                          @RequestParam(value = "view", required = false) String view) {
        return sessions.findMessageViews(sessionId, view);
    }

    @PostMapping(value = "/{sessionId}/messages", produces = "text/event-stream;charset=UTF-8")
    public Flux<ServerSentEvent<StreamEvent>> sendMessage(
        @PathVariable String sessionId, @RequestBody(required = false) ChatRequest request) {
        return sse(sessions.sendMessage(sessionId, SessionApiParser.toSendCommand(request)));
    }

    @PatchMapping("/{sessionId}/messages")
    public List<MessageView> reorderMessages(@PathVariable String sessionId,
                                             @RequestBody(required = false) MessageOrderRequest body) {
        return sessions.reorderMessages(sessionId, body == null ? null : body.orderedIds());
    }

    @PatchMapping("/{sessionId}/messages/{messageId}")
    public List<MessageView> updateMessage(@PathVariable String sessionId,
                                           @PathVariable String messageId,
                                           @RequestBody(required = false) MessageStatusRequest body) {
        return sessions.updateMessageStatus(sessionId, messageId, body == null ? null : body.status());
    }

    @DeleteMapping("/{sessionId}/messages/{messageId}")
    public List<MessageView> removeMessage(@PathVariable String sessionId,
                                           @PathVariable String messageId) {
        return sessions.removeMessage(sessionId, messageId);
    }

    private static Flux<ServerSentEvent<StreamEvent>> sse(Flux<StreamEvent> events) {
        return events.map(event -> ServerSentEvent.<StreamEvent>builder(event)
            .event(event.type())
            .build());
    }
}
