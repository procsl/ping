package cn.procsl.ping.boot.ai.session.output;

import cn.procsl.ping.boot.ai.session.command.ToolDecision;

import java.time.Instant;
import java.util.List;
import java.util.Map;

public record TimelineEvent<T>(String type, String id, String cursor, Instant timestamp, T body) {

    public static final String USER_MESSAGE = "message.user";
    public static final String ASSISTANT_MESSAGE = "message.assistant";
    public static final String TOOL_MESSAGE = "message.tool";
    public static final String APPROVAL_REQUESTED = "approval.requested";
    public static final String APPROVAL_DECIDED = "approval.decided";
    public static final String STATUS = "session.status";
    public static final String CONFIG_CHANGED = "session.config_changed";
    public static final String USAGE = "llm.usage";
    public static final String ERROR = "llm.error";
    public static final String QUEUE_CHANGED = "queue.changed";
    public static final String TEXT_DELTA = "llm.text.delta";
    public static final String REASONING_DELTA = "llm.reasoning.delta";

    public record MessageBody(String messageId, String role, String text, String reasoning,
                              List<ToolCallItem> toolCalls, List<ToolResultItem> toolResults,
                              List<String> fileIds, boolean interrupted) {
        public MessageBody {
            toolCalls = toolCalls == null ? List.of() : List.copyOf(toolCalls);
            toolResults = toolResults == null ? List.of() : List.copyOf(toolResults);
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        }
    }

    public record ToolCallItem(String id, String name, String arguments) {
    }

    public record ToolResultItem(String id, String name, String result, boolean isError) {
    }

    public record StatusBody(String status, String runId, String stopReason) {
    }

    public record DecisionBody(String questionEventId, List<ToolDecision> decisions) {
        public DecisionBody {
            decisions = decisions == null ? List.of() : List.copyOf(decisions);
        }
    }

    public record ConfigBody(Map<String, Object> values, List<String> clear) {
        public ConfigBody {
            values = values == null ? Map.of() : Map.copyOf(values);
            clear = clear == null ? List.of() : List.copyOf(clear);
        }
    }

    public record QueueBody(List<SessionState.QueueItem> items, boolean paused, String reason, String itemId) {
        public QueueBody {
            items = items == null ? List.of() : List.copyOf(items);
        }
    }

    public record DeltaBody(String text) {
    }

    public record ErrorBody(String code, String message) {
    }

    public record UsageBody(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    }
}
