package cn.procsl.ping.boot.ai.core;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** Agent 统一事件信封：只描述事件类型与负载，不承载具体领域字段。 */
public record AgentEvent(String type, Map<String, Object> payload) {

    private static final Pattern TYPE_PATTERN =
        Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$");
    private static final int MAX_TYPE_LENGTH = 128;

    public AgentEvent {
        requireType(type);
        Objects.requireNonNull(payload, "payload 不能为空");
        payload = Collections.unmodifiableMap(new LinkedHashMap<>(payload));
    }

    public AgentEvent(String type) {
        this(type, Map.of());
    }

    public static AgentEvent of(String type, Map<String, Object> payload) {
        return new AgentEvent(type, payload);
    }

    private static void requireType(String type) {
        if (type == null || type.isBlank()) {
            throw new IllegalArgumentException("事件 type 不能为空");
        }
        if (type.length() > MAX_TYPE_LENGTH
            || !TYPE_PATTERN.matcher(type).matches()) {
            throw new IllegalArgumentException("事件 type 必须为点分小写名称: " + type);
        }
    }
}
