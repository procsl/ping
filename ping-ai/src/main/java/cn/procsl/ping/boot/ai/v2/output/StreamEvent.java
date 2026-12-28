package cn.procsl.ping.boot.ai.v2.output;

import java.util.List;

public record StreamEvent<T>(String type, String sessionId, String turnId, T payload) {

    public static final String TEXT_DELTA = "llm.text.delta";
    public static final String REASONING_DELTA = "llm.reasoning.delta";
    public static final String TOOL_CALL = "llm.tool_call";
    public static final String TOOL_RESULT = "llm.tool_result";
    public static final String APPROVAL_REQUIRED = "llm.approval_required";
    public static final String USAGE = "llm.usage";
    public static final String QUEUE_CHANGED = "queue.changed";
    public static final String DONE = "llm.done";
    public static final String ERROR = "llm.error";
    public static final String CANCELLED = "llm.cancelled";

    public static final String QUEUE_ENQUEUED = "ENQUEUED";
    public static final String QUEUE_DISPATCHED = "DISPATCHED";
    public static final String QUEUE_COMPLETED = "COMPLETED";
    public static final String QUEUE_STEERED = "STEERED";
    public static final String QUEUE_REMOVED = "REMOVED";
    public static final String QUEUE_FAILED = "FAILED";
    public static final String QUEUE_PAUSED = "PAUSED";

    public StreamEvent {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("StreamEvent type 不能为空");
        }
        if (payload == null) {
            throw new IllegalArgumentException("StreamEvent payload 不能为空");
        }
    }

    public record TextDelta(String text) {
    }

    public record ReasoningDelta(String text) {
    }

    public record ToolCallData(String toolCallId, String name, String arguments) {
    }

    public record ToolResultData(String toolCallId, String name, String output, boolean isError) {
    }

    public record ApprovalData(String questionId, List<PendingApproval.Call> calls) {
        public ApprovalData {
            calls = calls == null ? List.of() : List.copyOf(calls);
        }
    }

    public record UsageData(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    }

    public record ErrorData(String code, String message) {
    }

    public record DoneData(String finishReason) {
    }

    public record ReasonData(String reason) {
    }

    public record QueueData(String reason, String itemId, List<SessionState.QueueItem> items) {
        public QueueData {
            items = items == null ? List.of() : List.copyOf(items);
        }

        public int pendingCount() {
            return items.size();
        }
    }
}
