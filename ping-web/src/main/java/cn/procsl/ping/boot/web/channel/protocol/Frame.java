package cn.procsl.ping.boot.web.channel.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;

public sealed interface Frame permits RequestFrame, ResponseFrame, PingFrame, PongFrame {

    @JsonProperty("frame_type")
    FrameType frameType();
}
