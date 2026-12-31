package cn.procsl.ping.boot.web.channel.protocol;

import com.fasterxml.jackson.annotation.JsonProperty;
import tools.jackson.databind.JsonNode;

import java.util.Map;

public record RequestFrame(
    @JsonProperty("frame_type") FrameType frameType,
    @JsonProperty("request_id") String requestId,
    @JsonProperty("method") String method,
    @JsonProperty("path") String path,
    @JsonProperty("headers") Map<String, String> headers,
    @JsonProperty("body") JsonNode body
) implements Frame {

    public RequestFrame {
        frameType = frameType == null ? FrameType.REQUEST : frameType;
        headers = headers == null ? Map.of() : Map.copyOf(headers);
    }

    public RequestFrame(String requestId, String method, String path,
                        Map<String, String> headers, JsonNode body) {
        this(FrameType.REQUEST, requestId, method, path, headers, body);
    }
}
