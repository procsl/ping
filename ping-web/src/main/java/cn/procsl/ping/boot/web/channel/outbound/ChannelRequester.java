package cn.procsl.ping.boot.web.channel.outbound;

import cn.procsl.ping.boot.common.ErrorVO;
import cn.procsl.ping.boot.web.channel.protocol.FrameWriter;
import cn.procsl.ping.boot.web.channel.protocol.RequestFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseFrame;
import cn.procsl.ping.boot.web.channel.protocol.ResponseHeaders;
import lombok.extern.slf4j.Slf4j;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.FluxSink;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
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
    private static final int MAX_PENDING = 1024;

    private final FrameWriter writer;
    private final JsonMapper json;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();
    private final Object lifecycleLock = new Object();
    private final Scheduler scheduler = Schedulers.parallel();
    private String closedReason;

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
        RequestFrame frame = new RequestFrame(requestId, method, path, headers,
            json.valueToTree(body));
        BlockingPending response = new BlockingPending();
        register(requestId, response);
        try {
            writer.write(frame);
            return response.await(timeout, path);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new RequestException(500, "通道请求被中断");
        } catch (RequestException ex) {
            throw ex;
        } catch (RuntimeException ex) {
            throw new RequestException(500, "通道请求发送失败: " + message(ex));
        } finally {
            removePending(requestId, response);
        }
    }

    @Override
    public Flux<JsonNode> stream(String method, String path, Object body) {
        return stream(method, path, body, Map.of(), DEFAULT_TIMEOUT);
    }

    @Override
    public Flux<JsonNode> stream(String method, String path, Object body,
                                 Map<String, String> headers) {
        return stream(method, path, body, headers, DEFAULT_TIMEOUT);
    }

    @Override
    public Flux<JsonNode> stream(String method, String path, Object body,
                                 Map<String, String> headers, Duration timeout) {
        String requestId = UUID.randomUUID().toString();
        RequestFrame frame = new RequestFrame(requestId, method, path, headers,
            json.valueToTree(body));
        return Flux.create(sink -> {
            StreamingPending response = new StreamingPending(requestId, path, timeout, sink);
            sink.onCancel(response::cancel);
            try {
                register(requestId, response);
            } catch (RequestException ex) {
                sink.error(ex);
                return;
            }
            response.start();
            try {
                writer.write(frame);
            } catch (RuntimeException ex) {
                response.fail(new RequestException(500, "通道请求发送失败: " + message(ex)));
            }
        });
    }

    /** 收到对端发回的 response 帧；返回 true 表示命中了本地未完成请求。 */
    public boolean acceptResponse(ResponseFrame frame) {
        String responseId = frame.responseId();
        if (responseId == null) {
            return false;
        }
        Pending response = pending.get(responseId);
        return response != null && response.accept(frame);
    }

    /** 连接关闭时唤醒所有等待者，避免阻塞到超时。 */
    public void close(String reason) {
        List<Pending> closing;
        String message = reason == null ? "通道已关闭" : reason;
        synchronized (lifecycleLock) {
            if (closedReason != null) {
                return;
            }
            closedReason = message;
            closing = List.copyOf(pending.values());
            pending.clear();
        }
        for (Pending response : closing) {
            response.close(message);
        }
    }

    private void register(String requestId, Pending response) {
        synchronized (lifecycleLock) {
            if (closedReason != null) {
                throw new RequestException(500, closedReason);
            }
            if (pending.size() >= MAX_PENDING) {
                throw new RequestException(503, "通道并发请求过多");
            }
            pending.put(requestId, response);
        }
    }

    private void removePending(String requestId, Pending response) {
        synchronized (lifecycleLock) {
            pending.remove(requestId, response);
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

    private static String message(Throwable error) {
        return error.getMessage() == null
            ? error.getClass().getSimpleName() : error.getMessage();
    }

    private interface Pending {

        boolean accept(ResponseFrame frame);

        void close(String reason);
    }

    private final class BlockingPending implements Pending {

        private final BlockingQueue<ResponseFrame> finalFrames = new LinkedBlockingQueue<>(1);
        private final Object itemLock = new Object();
        private JsonNode lastItem;
        private boolean finished;

        @Override
        public boolean accept(ResponseFrame frame) {
            ResponseHeaders headers = frame.headers();
            boolean finalFrame = headers == null || headers.finalFrame();
            synchronized (itemLock) {
                if (finished) {
                    return false;
                }
                if (!finalFrame) {
                    if (frame.body() != null) {
                        lastItem = frame.body();
                    }
                    return true;
                }
                finished = true;
                if (!finalFrames.offer(frame)) {
                    log.debug("[CHANNEL] 最终响应帧未入队，队列可能已有响应");
                }
                return true;
            }
        }

        @Override
        public void close(String reason) {
            accept(closedFrame(reason));
        }

        JsonNode await(Duration timeout, String path) throws InterruptedException {
            ResponseFrame response = finalFrames.poll(
                Math.max(0, timeout.toMillis()), TimeUnit.MILLISECONDS);
            if (response == null) {
                throw new RequestException(504, "通道请求超时: " + path);
            }
            ResponseHeaders headers = response.headers();
            int statusCode = headers == null ? 200 : headers.statusCode();
            JsonNode responseBody = response.body();
            if (statusCode >= 400) {
                throw new RequestException(statusCode, errorMessage(responseBody));
            }
            if (responseBody != null) {
                return responseBody;
            }
            synchronized (itemLock) {
                return lastItem;
            }
        }
    }

    private final class StreamingPending implements Pending {

        private final String requestId;
        private final String path;
        private final Duration timeout;
        private final FluxSink<JsonNode> sink;
        private final Object lock = new Object();
        private Disposable timeoutTask;
        private boolean terminated;

        private StreamingPending(String requestId, String path, Duration timeout,
                                 FluxSink<JsonNode> sink) {
            this.requestId = requestId;
            this.path = path;
            this.timeout = timeout;
            this.sink = sink;
        }

        void start() {
            synchronized (lock) {
                if (!terminated) {
                    armTimeout();
                }
            }
        }

        @Override
        public boolean accept(ResponseFrame frame) {
            synchronized (lock) {
                if (terminated) {
                    return false;
                }
                ResponseHeaders headers = frame.headers();
                int statusCode = headers == null ? 200 : headers.statusCode();
                if (statusCode >= 400) {
                    failLocked(new RequestException(statusCode, errorMessage(frame.body())));
                    return true;
                }
                if (frame.body() != null) {
                    sink.next(frame.body());
                    if (terminated) {
                        return true;
                    }
                }
                if (headers == null || headers.finalFrame()) {
                    completeLocked();
                } else {
                    armTimeout();
                }
                return true;
            }
        }

        @Override
        public void close(String reason) {
            fail(new RequestException(500, reason));
        }

        void fail(RequestException error) {
            synchronized (lock) {
                if (terminated) {
                    return;
                }
                failLocked(error);
            }
        }

        void cancel() {
            synchronized (lock) {
                if (terminated) {
                    return;
                }
                terminated = true;
                disposeTimeout();
            }
            removePending(requestId, this);
        }

        private void armTimeout() {
            disposeTimeout();
            long delay = Math.max(0, timeout.toNanos());
            timeoutTask = scheduler.schedule(() -> {
                synchronized (lock) {
                    if (terminated) {
                        return;
                    }
                    terminated = true;
                    disposeTimeout();
                }
                removePending(requestId, this);
                sink.error(new RequestException(504, "通道请求超时: " + path));
            }, delay, TimeUnit.NANOSECONDS);
        }

        private void disposeTimeout() {
            if (timeoutTask != null) {
                timeoutTask.dispose();
                timeoutTask = null;
            }
        }

        private void completeLocked() {
            terminated = true;
            disposeTimeout();
            removePending(requestId, this);
            sink.complete();
        }

        private void failLocked(RequestException error) {
            terminated = true;
            disposeTimeout();
            removePending(requestId, this);
            sink.error(error);
        }
    }
}
