package cn.procsl.ping.boot.ai.session.output;

import com.fasterxml.jackson.annotation.JsonValue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

public final class SessionState {

    public static final String IDLE = "IDLE";
    public static final String RUNNING = "RUNNING";
    public static final String PARKED = "PARKED";

    public static final StateProperty<String> STOP_REASON =
        new StateProperty<>("stopReason", String.class);
    public static final StateProperty<String> RUN_ID =
        new StateProperty<>("runId", String.class);
    public static final StateProperty<String> TURN_EVENT_ID =
        new StateProperty<>("turnEventId", String.class);
    public static final StateProperty<PendingApproval> PENDING_APPROVAL =
        new StateProperty<>("pendingApproval", PendingApproval.class);
    public static final StateProperty<QueueSnapshot> QUEUE =
        new StateProperty<>("queue", QueueSnapshot.class);
    public static final StateProperty<Boolean> QUEUE_PAUSED =
        new StateProperty<>("queuePaused", Boolean.class);
    public static final StateProperty<TimelineEvent.ErrorBody> LAST_ERROR =
        new StateProperty<>("lastError", TimelineEvent.ErrorBody.class);

    private final String type;
    private final Map<String, Object> values;

    public SessionState(String type, Map<String, Object> values) {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("状态类型不能为空");
        }
        this.type = type;
        Map<String, Object> copy = new LinkedHashMap<>();
        if (values != null) {
            values.forEach((key, value) -> { if (value != null) copy.put(key, value); });
        }
        this.values = Map.copyOf(copy);
    }

    public static Builder builder(String type) {
        return new Builder(type);
    }

    public String type() {
        return type;
    }

    public Map<String, Object> values() {
        return values;
    }

    @JsonValue
    public Map<String, Object> json() {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("type", type);
        for (Map.Entry<String, Object> entry : values.entrySet()) {
            map.put(snakeKey(entry.getKey()), entry.getValue());
        }
        return map;
    }

    private static String snakeKey(String key) {
        return switch (key) {
            case "stopReason" -> "stop_reason";
            case "runId" -> "run_id";
            case "turnEventId" -> "turn_event_id";
            case "pendingApproval" -> "pending_approval";
            case "queuePaused" -> "queue_paused";
            case "lastError" -> "last_error";
            default -> key;
        };
    }

    public <T> Optional<T> get(StateProperty<T> key) {
        Object value = values.get(key.name());
        if (value == null || !key.type().isInstance(value)) {
            return Optional.empty();
        }
        @SuppressWarnings("unchecked")
        T typed = (T) value;
        return Optional.of(typed);
    }

    public static final class Builder {
        private final String type;
        private final Map<String, Object> values = new LinkedHashMap<>();

        private Builder(String type) {
            this.type = type;
        }

        public <T> Builder put(StateProperty<T> key, T value) {
            if (value != null) {
                values.put(key.name(), value);
            }
            return this;
        }

        public SessionState build() {
            return new SessionState(type, values);
        }
    }

    public record QueueSnapshot(java.util.List<QueueItem> items) {
        public QueueSnapshot {
            items = items == null ? java.util.List.of() : java.util.List.copyOf(items);
        }
    }

    public record QueueItem(String itemId, String text, String delivery, String status, java.util.List<String> fileIds) {
        public QueueItem {
            fileIds = fileIds == null ? java.util.List.of() : java.util.List.copyOf(fileIds);
        }
    }
}
