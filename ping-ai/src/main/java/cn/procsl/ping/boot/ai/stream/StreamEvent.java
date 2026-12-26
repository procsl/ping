package cn.procsl.ping.boot.ai.stream;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/** 流式协议事件信封：只描述事件类型与负载，不承载具体领域字段。 */
public record StreamEvent(String type, Map<String, Object> payload) {

    private static final Pattern TYPE_PATTERN =
        Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$");
    private static final int MAX_TYPE_LENGTH = 128;

    public StreamEvent {
        requireType(type);
        Objects.requireNonNull(payload, "payload 不能为空");
        payload = Collections.unmodifiableMap(new LinkedHashMap<>(payload));
    }

    public StreamEvent(String type) {
        this(type, Map.of());
    }

    public static StreamEvent of(String type, Map<String, Object> payload) {
        return new StreamEvent(type, payload);
    }

    private static void requireType(String type) {
        if (isBlank(type)) {
            throw new IllegalArgumentException("事件 type 不能为空");
        }
        if (isInvalidFormat(type)) {
            throw new IllegalArgumentException("事件 type 必须为点分小写名称: " + type);
        }
    }

    private static boolean isBlank(String type) {
        return type == null || type.isBlank();
    }

    private static boolean isInvalidFormat(String type) {
        return type.length() > MAX_TYPE_LENGTH
            || !TYPE_PATTERN.matcher(type).matches();
    }
}
