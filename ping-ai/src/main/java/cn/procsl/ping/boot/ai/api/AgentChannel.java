package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.api.dto.SessionApiParser;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.ChatRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.CreateSessionRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.MessageOrderRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.MessageStatusRequest;
import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.channel.PathVariable;
import cn.procsl.ping.boot.ai.channel.QueryParam;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionManager.MessageView;
import cn.procsl.ping.boot.ai.session.SessionManager.Projection;
import cn.procsl.ping.boot.ai.session.SessionManager.QueueChange;
import cn.procsl.ping.boot.ai.session.SessionManager.SessionPage;
import cn.procsl.ping.boot.ai.session.SessionManager.SessionView;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

import java.util.List;

@Component
public class AgentChannel {

    private final SessionManager sessions;

    public AgentChannel(SessionManager sessions) {
        this.sessions = sessions;
    }

    @Mapping("/v1/ai/sessions")
    public SessionPage findSessions(@QueryParam(value = "offset", defaultValue = "1") int offset,
                                    @QueryParam(value = "limit", defaultValue = "20") int limit) {
        return sessions.list(offset, limit);
    }

    @Mapping(value = "/v1/ai/sessions", method = "POST")
    public SessionView createSession(CreateSessionRequest body) {
        return sessions.create(SessionApiParser.toCreateCommand(body));
    }

    @Mapping("/v1/ai/sessions/{sessionId}")
    public SessionView findSession(@PathVariable("sessionId") String sessionId,
                                   @QueryParam("projection") String projection) {
        return sessions.get(sessionId,
            "runtime".equals(projection) ? Projection.RUNTIME : Projection.FULL);
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}", method = "PUT")
    public SessionView updateSession(@PathVariable("sessionId") String sessionId, JsonNode body) {
        return sessions.update(sessionId, SessionApiParser.toUpdateCommand(body));
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}", method = "DELETE")
    public void deleteSession(@PathVariable("sessionId") String sessionId) {
        sessions.delete(sessionId);
    }

    @Mapping("/v1/ai/sessions/{sessionId}/messages")
    public List<MessageView> findMessages(@PathVariable("sessionId") String sessionId,
                                          @QueryParam("view") String view) {
        return sessions.messages(sessionId, SessionController.messageScope(view));
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}/messages", method = "POST")
    public Flux<StreamEvent> sendMessage(@PathVariable("sessionId") String sessionId,
                                         ChatRequest request) {
        return sessions.send(sessionId, SessionApiParser.toSendCommand(request));
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}/messages", method = "PATCH")
    public List<MessageView> reorderMessages(@PathVariable("sessionId") String sessionId,
                                             MessageOrderRequest body) {
        return sessions.changeQueue(sessionId,
            QueueChange.reorder(body == null ? null : body.orderedIds()));
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}/messages/{messageId}", method = "PATCH")
    public List<MessageView> updateMessage(@PathVariable("sessionId") String sessionId,
                                           @PathVariable("messageId") String messageId,
                                           MessageStatusRequest body) {
        return sessions.changeQueue(sessionId,
            QueueChange.status(messageId, body == null ? null : body.status()));
    }

    @Mapping(value = "/v1/ai/sessions/{sessionId}/messages/{messageId}", method = "DELETE")
    public List<MessageView> removeMessage(@PathVariable("sessionId") String sessionId,
                                           @PathVariable("messageId") String messageId) {
        return sessions.changeQueue(sessionId, QueueChange.remove(messageId));
    }
}
