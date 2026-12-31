package cn.procsl.ping.boot.web.channel.outbound;

import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.web.channel.protocol.FrameWriter;
import cn.procsl.ping.boot.web.channel.protocol.RequestFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseHeaders;
import lombok.extern.slf4j.Slf4j;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 绑定到某一条具体通道的主动请求器。
 *
 * <p>由传输适配器创建，内部只持有 {@link FrameWriter}，不认识具体传输。
 * 业务侧不要直接注入它，注入的是线程感知的 {@link RequesterProxy}。</p>
 */
@Slf4j
public final class ChannelRequester implements Requester {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(30);

    private final FrameWriter writer;
    private final JsonMapper json;
    private final Map<String, BlockingQueue<ResponseFrame>> pending = new ConcurrentHashMap<>();

    public ChannelRequester(FrameWriter writer, JsonMapper json) {
        this.writer = writer;
        this.json = json;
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
        BlockingQueue<ResponseFrame> responseQueue = new LinkedBlockingQueue<>(1);
        pending.put(requestId, responseQueue);

        try {
            RequestFrame frame = new RequestFrame(requestId, method, path, headers,
                json.valueToTree(body));
            writer.write(frame);
            return awaitResponse(path, responseQueue, timeout);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RequestException(500, "通道请求被中断");
        } finally {
            pending.remove(requestId);
        }
    }

    private JsonNode awaitResponse(String path, BlockingQueue<ResponseFrame> responseQueue,
                                   Duration timeout) throws InterruptedException {
        ResponseFrame response = responseQueue.poll(
            timeout.toMillis(), TimeUnit.MILLISECONDS);
        if (response == null) {
            throw new RequestException(504, "通道请求超时: " + path);
        }
        ResponseHeaders headers = response.headers();
        int statusCode = headers == null ? 200 : headers.statusCode();
        JsonNode responseBody = response.body();
        if (statusCode >= 400) {
            throw new RequestException(statusCode, errorMessage(responseBody));
        }
        return responseBody;
    }

    /** 收到对端发回的 response 帧；返回 true 表示命中了本地未完成请求。 */
    public boolean acceptResponse(ResponseFrame frame) {
        String responseId = frame.responseId();
        if (responseId == null) {
            return false;
        }
        if (frame.headers() != null && !frame.headers().finalFrame()) {
            return false;
        }
        BlockingQueue<ResponseFrame> queue = pending.get(responseId);
        return queue != null && queue.offer(frame);
    }

    /** 连接关闭时唤醒所有等待者，避免阻塞到超时。 */
    public void close(String reason) {
        ResponseFrame closed = closedFrame(reason);
        for (BlockingQueue<ResponseFrame> queue : pending.values()) {
            if (!queue.offer(closed)) {
                log.debug("[CHANNEL] 关闭唤醒帧未入队，等待队列可能已有响应");
            }
        }
    }

    private ResponseFrame closedFrame(String reason) {
        ResponseHeaders headers = new ResponseHeaders(500, null, null, true);
        JsonNode body = json.valueToTree(ErrorVO.builder("CHANNEL_CLOSED",
            reason == null ? "通道已关闭" : reason));
        return new ResponseFrame("", "", headers, body);
    }

    private static String errorMessage(JsonNode body) {
        if (body != null && body.isObject()) {
            if (body.hasNonNull("error_message")) {
                return body.get("error_message").asString();
            }
            if (body.hasNonNull("message")) {
                return body.get("message").asString();
            }
        }
        return body == null ? "channel request failed" : body.toString();
    }
}
