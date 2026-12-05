package cn.procsl.ping.boot.ai.channel;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 绑定到某一条具体通道的主动请求器。
 *
 * <p>由传输适配器创建（例如 {@code ChannelWebSocketHandler#requester}），
 * 内部只持有 {@link ChannelExchange.Writer}，不认识 WebSocket。
 * 业务侧不要直接注入它，注入的是线程感知的 {@link ChannelRequesterProxy}。</p>
 */
final class SessionChannelRequester implements ChannelRequester {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);
    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ChannelExchange.Writer writer;
    private final Map<String, BlockingQueue<JsonNode>> pending = new ConcurrentHashMap<>();

    SessionChannelRequester(ChannelExchange.Writer writer) {
        this.writer = writer;
    }

    @Override
    public JsonNode request(String method, String path, Object body) {
        return request(method, path, body, Map.of(), DEFAULT_TIMEOUT);
    }

    @Override
    public JsonNode request(String method, String path, Object body,
                            Map<String, String> headers) {
        return request(method, path, body, headers, DEFAULT_TIMEOUT);
    }

    @Override
    public JsonNode request(String method, String path, Object body,
                            Map<String, String> headers, Duration timeout) {
        String requestId = UUID.randomUUID().toString();
        BlockingQueue<JsonNode> responseQueue = new LinkedBlockingQueue<>(1);
        pending.put(requestId, responseQueue);

        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("frame_type", "request");
        frame.put("request_id", requestId);
        frame.put("method", method);
        frame.put("path", path);
        frame.put("headers", headers == null ? Map.of() : headers);
        frame.put("body", body);

        try {
            writer.write(frame);
            JsonNode response = responseQueue.poll(
                timeout.toMillis(), TimeUnit.MILLISECONDS);
            if (response == null) {
                throw new ChannelRequestException(504, "通道请求超时: " + path);
            }

            JsonNode responseHeaders = response.path("headers");
            int statusCode = responseHeaders.path("status_code").asInt(200);
            JsonNode responseBody = response.get("body");
            if (statusCode >= 400) {
                throw new ChannelRequestException(statusCode, errorMessage(responseBody));
            }
            return responseBody;
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ChannelRequestException(500, "通道请求被中断");
        } finally {
            pending.remove(requestId);
        }
    }

    /** 收到对端发回的 response 帧；返回 true 表示命中了本地未完成请求。 */
    boolean acceptResponse(JsonNode frame) {
        String responseId = text(frame, "response_id");
        if (responseId == null) {
            return false;
        }
        if (!frame.path("headers").path("is_final").asBoolean(true)) {
            return false;
        }
        BlockingQueue<JsonNode> queue = pending.get(responseId);
        return queue != null && queue.offer(frame);
    }

    /** 连接关闭时唤醒所有等待者，避免阻塞到超时。 */
    void close(String reason) {
        for (BlockingQueue<JsonNode> queue : pending.values()) {
            queue.offer(closedFrame(reason));
        }
    }

    private static JsonNode closedFrame(String reason) {
        Map<String, Object> headers = Map.of(
            "status_code", 500,
            "is_final", true);
        Map<String, Object> body = Map.of(
            "error_code", "CHANNEL_CLOSED",
            "error_message", reason == null ? "通道已关闭" : reason);
        Map<String, Object> frame = Map.of(
            "frame_type", "response",
            "response_id", "",
            "path", "",
            "headers", headers,
            "body", body);
        return JSON.valueToTree(frame);
    }

    private static String errorMessage(JsonNode body) {
        if (body != null && body.isObject() && body.hasNonNull("error_message")) {
            return body.get("error_message").asString();
        }
        return body == null ? "channel request failed" : body.toString();
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        return value.isMissingNode() || value.isNull() ? null : value.asString();
    }
}
