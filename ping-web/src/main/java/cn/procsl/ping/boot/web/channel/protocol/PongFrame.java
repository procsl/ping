package cn.procsl.ping.boot.web.channel.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;

public record PongFrame(
    @JsonProperty("frame_type") FrameType frameType,
    @JsonProperty("ts") long ts
) implements Frame {

    public PongFrame {
        frameType = frameType == null ? FrameType.PONG : frameType;
    }

    public PongFrame(long ts) {
        this(FrameType.PONG, ts);
    }
}
