package cn.procsl.ping.boot.ai.api;
import cn.procsl.ping.boot.ai.turn.ToolDecision;

import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.channel.PathVariable;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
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
        return sessions.chat(sessionId, request == null ? null : request.text(),
            request == null ? null : request.fileIds(),
            request == null ? null : request.modelFileIds());
    }

    @Mapping(value = "/v1/ai/sessions/{session_id}/decisions", method = "POST")
    public Flux<StreamEvent> decide(@PathVariable("session_id") String sessionId,
                                    DecisionRequest request) {
        if (request == null) {
            throw invalidArgument("question_id 不能为空");
        }
        String questionId = requireQuestionId(request.questionId());
        return sessions.decide(sessionId, questionId, requireDecisions(request.decisions()));
    }

    @Mapping(value = "/v1/ai/sessions/{session_id}/resume", method = "POST")
    public Flux<StreamEvent> resume(@PathVariable("session_id") String sessionId,
                                    ResumeRequest request) {
        Long requested = request == null ? null : request.offset();
        if (requested != null && requested < 0) {
            throw invalidArgument("offset 不能小于 0");
        }
        return sessions.resume(sessionId, requested == null ? 0L : requested);
    }

    private static String requireQuestionId(String questionId) {
        if (questionId == null || questionId.isBlank()) {
            throw invalidArgument("question_id 不能为空");
        }
        return questionId;
    }

    private static List<ToolDecision> requireDecisions(
        List<ToolDecision> decisions) {
        if (decisions == null) {
            throw invalidArgument("decisions 不能为空");
        }
        return decisions;
    }

    private static ServiceException invalidArgument(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    @Mapping(value = "/v1/ai/sessions/{session_id}/cancel", method = "POST")
    public void cancel(@PathVariable("session_id") String sessionId) {
        sessions.cancel(sessionId);
    }

    public record ChatRequest(String text, List<String> fileIds, List<String> modelFileIds) {
    }

    public record DecisionRequest(String questionId,
                                  List<ToolDecision> decisions) {
    }

    public record ResumeRequest(Long offset) {
    }
}
