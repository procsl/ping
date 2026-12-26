package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.model.SseCompletionGuard;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("SSE 流完成标记守卫")
class SseCompletionGuardTest {

    private HttpServer server;
    private final AtomicReference<String> nextBody = new AtomicReference<>();
    private final List<Long> chunkSizes = new ArrayList<>();

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", this::handle);
        server.setExecutor(java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor());
        server.start();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    @DisplayName("正常以 data: [DONE] 结束的 SSE 流完整读取不报错")
    void completeDoneStreamReadsFully() throws Exception {
        String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"hi\"},\"finish_reason\":null}]}\n\n"
            + "data: {\"choices\":[{\"delta\":{},\"finish_reason\":\"stop\"}]}\n\n"
            + "data: [DONE]\n\n";
        nextBody.set(sse);

        String body = readAll();

        assertEquals(sse, body);
    }

    @Test
    @DisplayName("部分兼容服务只发非空 finish_reason 不发 [DONE] 时正常放行")
    void finishReasonWithoutDoneMarkerIsAccepted() throws Exception {
        String sse = "data: {\"choices\":[{\"delta\":{\"content\":\"ok\"},\"finish_reason\":\"stop\"}]}\n\n";
        nextBody.set(sse);

        assertEquals(sse, readAll());
    }

    @Test
    @DisplayName("[DONE] 标记跨多个网络包拆分时仍能识别不误判断流")
    void doneMarkerSplitAcrossPacketsIsRecognized() throws Exception {
        nextBody.set("data: {\"choices\":[{\"delta\":{\"content\":\"a\"},\"finish_reason\":null}]}\n\n"
            + "data: [DO" + "NE]\n\n");
        chunkSizes.clear();
        chunkSizes.add(74L);
        chunkSizes.add(2L);
        chunkSizes.add(30L);

        String body = readAll();

        assertTrue(body.endsWith("data: [DONE]\n\n"), "分片读取结果不完整: " + body);
    }

    @Test
    @DisplayName("输出部分正文后无完成标记提前 EOF 抛 EOFException")
    void truncatedStreamWithoutCompletionSignalThrowsEof() {
        nextBody.set("data: {\"choices\":[{\"delta\":{\"content\":\"半截回复\"},\"finish_reason\":null}]}\n\n");

        java.io.EOFException error = assertThrows(java.io.EOFException.class, this::readAll);
        assertNotNull(error.getMessage());
    }

    @Test
    @DisplayName("空 SSE 响应体直接 EOF 抛 EOFException")
    void emptySseStreamThrowsEof() {
        nextBody.set("");

        java.io.EOFException error = assertThrows(java.io.EOFException.class, this::readAll);
        assertNotNull(error.getMessage());
    }

    private String readAll() throws IOException {
        SseCompletionGuard.CompletionInterceptor interceptor =
            new SseCompletionGuard.CompletionInterceptor();
        OkHttpClient client = new OkHttpClient.Builder()
            .connectTimeout(Duration.ofSeconds(3))
            .readTimeout(Duration.ofSeconds(3))
            .addInterceptor(interceptor)
            .build();
        Request request = new Request.Builder()
            .url("http://127.0.0.1:" + server.getAddress().getPort() + "/v1/chat/completions")
            .post(okhttp3.RequestBody.create("{}", MediaType.get("application/json")))
            .build();
        try (Response response = client.newCall(request).execute()) {
            assertNotNull(response.body());
            return response.body().string();
        }
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = nextBody.get() == null ? "" : nextBody.get();
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/event-stream;charset=utf-8");
        exchange.sendResponseHeaders(200, 0);
        try (OutputStream out = exchange.getResponseBody()) {
            if (chunkSizes.isEmpty()) {
                out.write(bytes);
                out.flush();
            } else {
                int offset = 0;
                for (int i = 0; i < chunkSizes.size() && offset < bytes.length; i++) {
                    int len = (int) Math.min(chunkSizes.get(i), bytes.length - offset);
                    out.write(bytes, offset, len);
                    out.flush();
                    offset += len;
                }
                if (offset < bytes.length) {
                    out.write(bytes, offset, bytes.length - offset);
                    out.flush();
                }
            }
        }
    }

}
