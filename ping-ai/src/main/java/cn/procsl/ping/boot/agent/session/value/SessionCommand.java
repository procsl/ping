package cn.procsl.ping.boot.agent.session.value;

import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.List;
import java.util.Map;

@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
@JsonSubTypes({
    @JsonSubTypes.Type(value = SessionCommand.Message.class, name = "message"),
    @JsonSubTypes.Type(value = SessionCommand.Approval.class, name = "approval"),
    @JsonSubTypes.Type(value = SessionCommand.Cancel.class, name = "cancel"),
    @JsonSubTypes.Type(value = SessionCommand.Configure.class, name = "configure")
})
public sealed interface SessionCommand {

    String commandId();

    record Message(String text, List<String> fileIds, String commandId)
        implements SessionCommand {

        public Message {
            if (text == null || text.isBlank()) {
                throw new IllegalArgumentException("消息内容不能为空");
            }
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        }

        public static Message of(String text) {
            return new Message(text, List.of(), null);
        }

        public Message withCommandId(String value) {
            return new Message(text, fileIds, value);
        }
    }

    record Approval(String questionId, List<ToolDecision> decisions, String commandId)
        implements SessionCommand {

        public Approval {
            if (questionId == null || questionId.isBlank()) {
                throw new IllegalArgumentException("questionId 不能为空");
            }
            decisions = decisions == null ? List.of() : List.copyOf(decisions);
        }

        public record ToolDecision(String toolCallId, boolean approved, String message) {
            public ToolDecision {
                if (toolCallId == null || toolCallId.isBlank()) {
                    throw new IllegalArgumentException("toolCallId 不能为空");
                }
            }
        }
    }

    record Cancel(String reason, String targetItemId, String commandId) implements SessionCommand {
    }

    record Configure(String title, Boolean archived, Map<String, Object> values,
                     List<String> clear, String commandId) implements SessionCommand {
        public Configure {
            values = values == null ? Map.of() : Map.copyOf(values);
            clear = clear == null ? List.of() : List.copyOf(clear);
        }
    }
}
