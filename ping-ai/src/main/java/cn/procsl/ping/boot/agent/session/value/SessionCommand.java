package cn.procsl.ping.boot.agent.session.value;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonSubTypes;
import com.fasterxml.jackson.annotation.JsonTypeInfo;

import java.util.List;
import java.util.Locale;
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

    record Message(String text, List<String> fileIds, Delivery delivery, String commandId)
        implements SessionCommand {

        public Message {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            delivery = delivery == null ? Delivery.AUTO : delivery;
        }

        public static Message of(String text) {
            return new Message(text, List.of(), Delivery.AUTO, null);
        }

        public Message withCommandId(String value) {
            return new Message(text, fileIds, delivery, value);
        }

        public Message withDelivery(Delivery value) {
            return new Message(text, fileIds, value, commandId);
        }

        public enum Delivery {
            AUTO, IMMEDIATE, QUEUE, STEER;

            @JsonCreator
            public static Delivery parse(String value) {
                if (value == null || value.isBlank()) {
                    return AUTO;
                }
                String normalized = value.trim().toUpperCase(Locale.ROOT);
                for (Delivery delivery : values()) {
                    if (delivery.name().equals(normalized)) {
                        return delivery;
                    }
                }
                throw new IllegalArgumentException("不支持的 delivery: " + value);
            }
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
