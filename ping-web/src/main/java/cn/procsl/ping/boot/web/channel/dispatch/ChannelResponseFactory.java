package cn.procsl.ping.boot.web.channel.dispatch;

import cn.procsl.ping.boot.common.ErrorEntity;
import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.web.channel.outbound.Requester;
import cn.procsl.ping.boot.web.channel.protocol.ResponseFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseHeaders;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.codec.ServerSentEvent;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Slf4j
final class ChannelResponseFactory {

    private final JsonMapper json;

    ChannelResponseFactory(JsonMapper json) {
        this.json = json;
    }

    ResponseFrame success(String requestId, String path, Object result) {
        return response(requestId, path, 200, null, true, json.valueToTree(result));
    }

    ResponseFrame stream(String requestId, String path, Object item) {
        if (item instanceof ServerSentEvent<?> sse) {
            String event = sse.event();
            String eventType = event == null || event.isBlank() ? "message" : event;
            return response(requestId, path, 206, eventType, false, json.valueToTree(sse.data()));
        }
        return response(requestId, path, 206, "message", false, json.valueToTree(item));
    }

    ResponseFrame streamComplete(String requestId, String path) {
        return response(requestId, path, 200, "complete", true, null);
    }

    ResponseFrame streamError(String requestId, String path, Throwable error) {
        int statusCode = 500;
        String code = "CHANNEL_STREAM_ERROR";
        if (error instanceof ErrorEntity errorEntity) {
            statusCode = errorEntity.getStatusCode();
            code = errorEntity.getCode();
        } else if (error instanceof IllegalArgumentException) {
            statusCode = 400;
            code = "INVALID_ARGUMENT";
        } else if (error instanceof Requester.RequestException requestError) {
            statusCode = requestError.statusCode();
            code = statusCode == 404 ? "NOT_FOUND" : "CHANNEL_ERROR";
        }
        log.warn("[CHANNEL] stream failed: {}", error.getMessage());
        return response(requestId, path, statusCode, "error", true,
            errorBody(code, message(error)));
    }

    ResponseFrame error(String requestId, String path, Throwable cause) {
        if (cause instanceof ErrorEntity error) {
            log.debug("[CHANNEL] service rejected: {}", error.getMessage());
            return error(requestId, path, error.getStatusCode(),
                error.getCode(), message(cause));
        }
        if (cause instanceof IllegalArgumentException) {
            log.debug("[CHANNEL] invalid argument: {}", cause.getMessage());
            return error(requestId, path, 400, "INVALID_ARGUMENT", message(cause));
        }
        int statusCode = cause instanceof Requester.RequestException requestError
            ? requestError.statusCode() : 500;
        log.warn("[CHANNEL] handler failed: {}", cause.getMessage(), cause);
        return error(requestId, path, statusCode,
            statusCode == 404 ? "NOT_FOUND" : "CHANNEL_ERROR", message(cause));
    }

    ResponseFrame invalidRequest(String requestId, String path, Exception error) {
        return error(requestId, path, 400, "INVALID_ARGUMENT", message(error));
    }

    ResponseFrame error(String requestId, String path,
                               int statusCode, String code, String message) {
        return response(requestId == null ? "unknown" : requestId,
            path == null ? "" : path, statusCode, null, true,
            errorBody(code, message == null ? "unknown" : message));
    }

    private ResponseFrame response(String requestId, String path, int statusCode,
                                   String eventType, boolean finalFrame, JsonNode body) {
        ResponseHeaders headers = new ResponseHeaders(statusCode, eventType, finalFrame);
        return new ResponseFrame(requestId, path, headers, body);
    }

    private JsonNode errorBody(String code, String message) {
        return json.valueToTree(ErrorVO.builder(
            code == null ? "CHANNEL_ERROR" : code,
            message == null ? "unknown" : message));
    }

    private static String message(Throwable error) {
        return error.getMessage() == null
            ? error.getClass().getSimpleName() : error.getMessage();
    }
}
