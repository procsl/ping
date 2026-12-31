package cn.procsl.ping.boot.web.channel.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;

public record PingFrame(
    @JsonProperty("frame_type") FrameType frameType,
    @JsonProperty("ts") long ts
) implements Frame {

    public PingFrame {
        frameType = frameType == null ? FrameType.PING : frameType;
    }

    public PingFrame(long ts) {
        this(FrameType.PING, ts);
    }
}
