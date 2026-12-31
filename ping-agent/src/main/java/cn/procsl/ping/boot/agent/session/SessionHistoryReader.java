package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.domain.StoredSessionEvent;
import cn.procsl.ping.boot.agent.session.value.SessionHistoryPage;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import org.springaicommunity.session.turn.Answer;
import org.springaicommunity.session.turn.Question;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnEventTypes;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiFunction;

final class SessionHistoryReader {

    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");
    private static final Map<String, BiFunction<Long, SessionEvent, SessionStreamEvent>> CONVERTERS = Map.of(
        "USER", (index, event) -> event.getMessage() instanceof UserMessage user
            ? SessionStreamEvent.User.of(event.getId(), user, index) : null,
        "ASSISTANT", (index, event) -> event.getMessage() instanceof AssistantMessage assistant
            ? SessionStreamEvent.Assistant.of(event.getId(), assistant, index) : null,
        "TOOL", (index, event) -> event.getMessage() instanceof ToolResponseMessage tool
            ? SessionStreamEvent.Tool.of(event.getId(), tool, index) : null,
        ERROR_EVENT_TYPE.name(), (index, event) -> SessionStreamEvent.Error.of(
            Objects.toString(event.getPayload().get("code"), "TURN_ERROR"),
            Objects.toString(event.getPayload().get("message"), ""), index),
        TurnEventTypes.QUESTION.name(), (index, event) -> toApproval(event),
        TurnEventTypes.ANSWER.name(), (index, event) -> toApprovalResult(index, event)
    );

    private final String sessionId;
    private final SessionRepositoryAdapter sessionRepository;

    SessionHistoryReader(String sessionId, SessionRepositoryAdapter sessionRepository) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId 不能为空");
        this.sessionRepository = Objects.requireNonNull(sessionRepository, "sessionRepository 不能为空");
    }

    SessionHistoryPage history(int offset, int limit) {
        if (offset < 1) {
            throw new IllegalArgumentException("offset 必须从 1 开始");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        List<SessionStreamEvent> events = this.sessionRepository.findRows(this.sessionId).stream()
            .map(this::toStreamEvent)
            .filter(Objects::nonNull)
            .toList();
        long start = offset - 1L;
        int fromIndex = (int) Math.min(start, events.size());
        int toIndex = (int) Math.min(start + limit, events.size());
        return new SessionHistoryPage(events.subList(fromIndex, toIndex), events.size(), toIndex < events.size());
    }

    private SessionStreamEvent toStreamEvent(StoredSessionEvent row) {
        String key = row.getMessageType() != null ? row.getMessageType() : row.getEventType();
        BiFunction<Long, SessionEvent, SessionStreamEvent> converter = CONVERTERS.get(key);
        return converter != null ? converter.apply(row.getSeq(), this.sessionRepository.toEvent(row)) : null;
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
}
