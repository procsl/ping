package cn.procsl.ping.boot.web.channel.protocol;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

public enum FrameType {

    REQUEST("request"),
    RESPONSE("response"),
    PING("ping"),
    PONG("pong");

    private final String value;

    FrameType(String value) {
        this.value = value;
    }

    @JsonValue
    public String value() {
        return value;
    }

    @JsonCreator
    public static FrameType from(String value) {
        for (FrameType type : values()) {
            if (type.value.equals(value)) {
                return type;
            }
        }
        return null;
    }
}
