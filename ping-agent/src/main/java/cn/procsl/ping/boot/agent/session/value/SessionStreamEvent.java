package cn.procsl.ping.boot.agent.session.value;

import com.fasterxml.jackson.annotation.JsonProperty;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;

import java.util.List;
import java.util.Objects;

public sealed interface SessionStreamEvent {

    @JsonProperty("type")
    String type();

    record User(String messageId, UserMessage message, long index) implements SessionStreamEvent {

        public User {
            Objects.requireNonNull(message, "message 不能为空");
        }

        public static User of(String messageId, UserMessage message, long index) {
            return new User(messageId, message, index);
        }

        @Override
        public String type() {
            return "message.user";
        }
    }

    record Assistant(String messageId, AssistantMessage message, long index) implements SessionStreamEvent {

        public Assistant {
            Objects.requireNonNull(message, "message 不能为空");
        }

        public static Assistant of(String messageId, AssistantMessage message, long index) {
            return new Assistant(messageId, message, index);
        }

        @Override
        public String type() {
            return "message.assistant";
        }
    }

    record Tool(String messageId, ToolResponseMessage message, long index) implements SessionStreamEvent {

        public Tool {
            Objects.requireNonNull(message, "message 不能为空");
        }

        public static Tool of(String messageId, ToolResponseMessage message, long index) {
            return new Tool(messageId, message, index);
        }

        @Override
        public String type() {
            return "message.tool";
        }
    }

    record Delta(AssistantMessage message) implements SessionStreamEvent {
        public Delta {
            Objects.requireNonNull(message, "message 不能为空");
        }

        public static Delta of(AssistantMessage message) {
            return new Delta(message);
        }

        @Override
        public String type() {
            return "llm.text.delta";
        }
    }

    record Approval(String questionId, List<Call> toolCalls) implements SessionStreamEvent {

        public Approval {
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
        }

        public static Approval of(String questionId, List<Call> toolCalls) {
            return new Approval(questionId, toolCalls);
        }

        @Override
        public String type() {
            return "approval.requested";
        }

        public record Call(String key, String name, String arguments) {
        }
    }

    record ApprovalResult(String answerId, String questionId, List<Decision> decisions, long index)
        implements SessionStreamEvent {

        public ApprovalResult {
            if (answerId == null || answerId.isBlank()) {
                throw new IllegalArgumentException("answerId 不能为空");
            }
            if (questionId == null || questionId.isBlank()) {
                throw new IllegalArgumentException("questionId 不能为空");
            }
            decisions = decisions == null ? List.of() : List.copyOf(decisions);
        }

        public static ApprovalResult of(String answerId, String questionId, List<Decision> decisions, long index) {
            return new ApprovalResult(answerId, questionId, decisions, index);
        }

        @Override
        public String type() {
            return "approval.resolved";
        }

        public record Decision(String toolCallId, boolean approved, String message) {
            public Decision {
                if (toolCallId == null || toolCallId.isBlank()) {
                    throw new IllegalArgumentException("toolCallId 不能为空");
                }
            }
        }
    }

    record Ack(String commandId) implements SessionStreamEvent {
        public static Ack of(String commandId) {
            return new Ack(commandId);
        }

        @Override
        public String type() {
            return "session.ack";
        }
    }

    record TurnEnd(String status) implements SessionStreamEvent {

        public static final String COMPLETED = "completed";
        public static final String WAITING_APPROVAL = "waiting_approval";
        public static final String FAILED = "failed";

        public TurnEnd {
            if (status == null || status.isBlank()) {
                throw new IllegalArgumentException("status 不能为空");
            }
        }

        public static TurnEnd completed() {
            return new TurnEnd(COMPLETED);
        }

        public static TurnEnd waitingApproval() {
            return new TurnEnd(WAITING_APPROVAL);
        }

        public static TurnEnd failed() {
            return new TurnEnd(FAILED);
        }

        @Override
        public String type() {
            return "session.turn.end";
        }
    }

    record Error(String code, String message, long index) implements SessionStreamEvent {
        public static Error of(String code, String message) {
            return new Error(code, message, 0L);
        }

        public static Error of(String code, String message, long index) {
            return new Error(code, message, index);
        }

        @Override
        public String type() {
            return "session.error";
        }
    }
}
