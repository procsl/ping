package cn.procsl.ping.boot.ai.cli;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.ByteBuffer;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

final class PingAiWebSocketClient {

    private final String wsUrl;
    private final JsonMapper json = JsonMapper.builder().build();
    private final Duration requestTimeout;

    PingAiWebSocketClient(String server, Duration requestTimeout) {
        this.wsUrl = PingAiHttpClient.wsUrl(server);
        this.requestTimeout = requestTimeout;
    }

    void streamRun(Map<String, Object> body, Consumer<String> lineConsumer) throws Exception {
        HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .build();
        QueueListener listener = new QueueListener(json);
        WebSocket socket = http.newWebSocketBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .buildAsync(java.net.URI.create(wsUrl), listener)
            .get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);

        String requestId = UUID.randomUUID().toString();
        Map<String, Object> frame = new LinkedHashMap<>();
        frame.put("frame_type", "request");
        frame.put("request_id", requestId);
        frame.put("method", "POST");
        frame.put("path", "/v1/ai/runs");
        frame.put("headers", Map.of());
        frame.put("body", body);

        long deadline = System.nanoTime() + requestTimeout.toNanos();
        try {
            socket.sendText(json.writeValueAsString(frame), true)
                .get(requestTimeout.toMillis(), TimeUnit.MILLISECONDS);
            while (true) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    throw new IOException("WebSocket 运行超时: " + wsUrl);
                }
                Object item = listener.queue.poll(remainingNanos, TimeUnit.NANOSECONDS);
                if (item == null) {
                    throw new IOException("WebSocket 响应超时: " + wsUrl);
                }
                if (item instanceof Throwable error) {
                    if (error instanceof Exception exception) {
                        throw exception;
                    }
                    throw new IOException("WebSocket 通道异常", error);
                }
                JsonNode node = (JsonNode) item;
                String responseId = text(node.get("response_id"));
                if (!requestId.equals(responseId) && !"unknown".equals(responseId)) {
                    continue;
                }
                JsonNode headers = node.path("headers");
                int status = headers.path("status_code").asInt(200);
                boolean isFinal = headers.path("is_final").asBoolean(true);
                if (!isFinal) {
                    lineConsumer.accept(json.writeValueAsString(node.get("body")));
                }
                if (isFinal) {
                    if (status >= 400) {
                        throw new PingAiHttpClient.HttpFailure(status,
                            json.writeValueAsString(node.get("body")));
                    }
                    return;
                }
            }
        } finally {
            try {
                socket.sendClose(WebSocket.NORMAL_CLOSURE, "done")
                    .get(2, TimeUnit.SECONDS);
            } catch (Exception ignored) {
                socket.abort();
            }
        }
    }

    private static String text(JsonNode node) {
        return node == null || node.isNull() ? null : node.asString();
    }

    private static final class QueueListener implements WebSocket.Listener {
        private final JsonMapper json;
        private final BlockingQueue<Object> queue = new LinkedBlockingQueue<>();
        private final StringBuilder textBuffer = new StringBuilder();

        QueueListener(JsonMapper json) {
            this.json = json;
        }

        @Override
        public void onOpen(WebSocket webSocket) {
            webSocket.request(1);
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onText(
                WebSocket webSocket, CharSequence data, boolean last) {
            textBuffer.append(data);
            if (last) {
                String payload = textBuffer.toString();
                textBuffer.setLength(0);
                try {
                    queue.offer(json.readTree(payload));
                } catch (RuntimeException error) {
                    queue.offer(new IOException("通道响应不是合法 JSON", error));
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onBinary(
                WebSocket webSocket, ByteBuffer data, boolean last) {
            webSocket.request(1);
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            queue.offer(error instanceof Exception ? error
                : new IOException("WebSocket 异常", error));
        }

        @Override
        public java.util.concurrent.CompletionStage<?> onClose(
                WebSocket webSocket, int statusCode, String reason) {
            queue.offer(new IOException("WebSocket 已关闭: " + statusCode + " " + reason));
            return null;
        }
    }
}
