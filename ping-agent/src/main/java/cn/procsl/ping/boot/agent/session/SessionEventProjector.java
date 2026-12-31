package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import org.springaicommunity.session.turn.Answer;
import org.springaicommunity.session.turn.Question;
import org.springaicommunity.session.turn.SessionStatusEvents;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnEventTypes;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;

import java.util.List;
import java.util.Objects;

final class SessionEventProjector {

    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");

    private SessionEventProjector() {
    }

    static SessionStreamEvent project(long index, SessionEvent event) {
        if (event == null) {
            return null;
        }
        if (event.hasMessage()) {
            return projectMessage(index, event);
        }
        String type = event.getType().name();
        if (ERROR_EVENT_TYPE.name().equals(type)) {
            return SessionStreamEvent.Error.of(
                Objects.toString(event.getPayload().get("code"), "TURN_ERROR"),
                Objects.toString(event.getPayload().get("message"), ""), index);
        }
        if (TurnEventTypes.QUESTION.name().equals(type)) {
            return toApproval(event);
        }
        if (TurnEventTypes.ANSWER.name().equals(type)) {
            return toApprovalResult(index, event);
        }
        if (TurnEventTypes.STATUS.name().equals(type)) {
            return toTurnEnd(event);
        }
        return null;
    }

    private static SessionStreamEvent projectMessage(long index, SessionEvent event) {
        MessageType type = event.getMessageType();
        if (type == MessageType.USER && event.getMessage() instanceof UserMessage user) {
            return SessionStreamEvent.User.of(event.getId(), user, index);
        }
        if (type == MessageType.ASSISTANT && event.getMessage() instanceof AssistantMessage assistant) {
            return SessionStreamEvent.Assistant.of(event.getId(), assistant, index);
        }
        if (type == MessageType.TOOL && event.getMessage() instanceof ToolResponseMessage tool) {
            return SessionStreamEvent.Tool.of(event.getId(), tool, index);
        }
        return null;
    }

    private static SessionStreamEvent toApproval(SessionEvent event) {
        Question question = Question.from(event);
        if (!Question.KIND_TOOL_CONFIRMATION.equals(question.kind())) {
            return null;
        }
        ToolConfirmationQuestion confirmation = ToolConfirmationQuestion.from(question);
        List<SessionStreamEvent.Approval.Call> calls = confirmation.toolCalls().stream()
            .map(call -> new SessionStreamEvent.Approval.Call(call.key(), call.name(), call.arguments()))
            .toList();
        return SessionStreamEvent.Approval.of(event.getId(), calls);
    }

    private static SessionStreamEvent toApprovalResult(long index, SessionEvent event) {
        try {
            Answer answer = Answer.from(event);
            ToolCallDecisions decisions = ToolConfirmationQuestion.decisions(answer);
            List<SessionStreamEvent.ApprovalResult.Decision> mapped = decisions.decisions().stream()
                .map(decision -> new SessionStreamEvent.ApprovalResult.Decision(
                    decision.toolCallId(), decision.allowed(), decision.message()))
                .toList();
            return SessionStreamEvent.ApprovalResult.of(event.getId(), answer.questionEventId(), mapped, index);
        } catch (IllegalArgumentException error) {
            return null;
        }
    }

    private static SessionStreamEvent toTurnEnd(SessionEvent event) {
        String status = Objects.toString(event.getPayload().get(SessionStatusEvents.PAYLOAD_STATUS), "");
        if (!"IDLE".equals(status)) {
            return null;
        }
        String reason = Objects.toString(event.getPayload().get(SessionStatusEvents.PAYLOAD_STOP_REASON), "");
        if ("REQUIRES_ACTION".equals(reason)) {
            return SessionStreamEvent.TurnEnd.waitingApproval();
        }
        if ("ERROR".equals(reason)) {
            return SessionStreamEvent.TurnEnd.failed();
        }
        return SessionStreamEvent.TurnEnd.completed();
    }
}
