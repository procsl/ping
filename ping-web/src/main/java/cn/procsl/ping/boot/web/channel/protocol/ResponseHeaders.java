package cn.procsl.ping.boot.web.channel.protocol;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ResponseHeaders(
    @JsonProperty("status_code") int statusCode,
    @JsonProperty("content_type") String contentType,
    @JsonProperty("event_type") String eventType,
    @JsonProperty("is_final") boolean finalFrame
) {

    public static final String APPLICATION_JSON = "application/json";

    public ResponseHeaders(int statusCode, String eventType, boolean finalFrame) {
        this(statusCode, APPLICATION_JSON, eventType, finalFrame);
    }
}
