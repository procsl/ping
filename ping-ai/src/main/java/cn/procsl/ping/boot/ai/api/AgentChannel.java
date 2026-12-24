package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.channel.PathVariable;
import cn.procsl.ping.boot.ai.core.ServiceException;
import cn.procsl.ping.boot.ai.core.SessionManager;
import cn.procsl.ping.boot.ai.core.StreamEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.List;

/** Agent 通道接口：流式发送消息、提交审批决定、取消执行。 */
@Component
public class AgentChannel {

    private final SessionManager sessions;

    public AgentChannel(SessionManager sessions) {
        this.sessions = sessions;
    }

    @Mapping(value = "/v1/ai/sessions/{session_id}/messages", method = "POST")
    public Flux<StreamEvent> send(@PathVariable("session_id") String sessionId,
                                  ChatRequest request) {
        if (request == null || request.text() == null || request.text().isBlank()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "text 不能为空");
        }
        return sessions.chat(sessionId, request.text());
    }

    @Mapping(value = "/v1/ai/sessions/{session_id}/decisions", method = "POST")
    public Flux<StreamEvent> decide(@PathVariable("session_id") String sessionId,
                                    DecisionRequest request) {
        if (request == null || request.questionId() == null || request.questionId().isBlank()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "question_id 不能为空");
        }
        if (request.decisions() == null) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "decisions 不能为空");
        }
        return sessions.decide(sessionId, request.questionId(), request.decisions());
    }

    @Mapping(value = "/v1/ai/sessions/{session_id}/cancel", method = "POST")
    public void cancel(@PathVariable("session_id") String sessionId) {
        sessions.cancel(sessionId);
    }

    public record ChatRequest(String text) {
    }

    public record DecisionRequest(String questionId,
                                  List<SessionManager.ToolDecision> decisions) {
    }
}
