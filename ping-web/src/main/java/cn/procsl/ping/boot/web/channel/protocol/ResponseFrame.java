package cn.procsl.ping.boot.web.channel.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;

public record ResponseFrame(
    @JsonProperty("frame_type") FrameType frameType,
    @JsonProperty("response_id") String responseId,
    @JsonProperty("path") String path,
    @JsonProperty("headers") ResponseHeaders headers,
    @JsonProperty("body") JsonNode body
) implements Frame {

    public ResponseFrame {
        frameType = frameType == null ? FrameType.RESPONSE : frameType;
    }

    public ResponseFrame(String responseId, String path, ResponseHeaders headers, JsonNode body) {
        this(FrameType.RESPONSE, responseId, path, headers, body);
    }
}
