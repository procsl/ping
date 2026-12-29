package cn.procsl.ping.boot.agent.session.replay;

import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import reactor.core.Disposable;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpenAiSseReplayServerTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void replaysRealTextStreamByteForByte() throws Exception {
        String sse = loadResource("text-basic.sse");
        String expectedText = expectedText(sse);
        assertTrue(expectedText.length() > 50);

        try (OpenAiSseReplayServer server = new OpenAiSseReplayServer(List.of(sse), Duration.ZERO, 0).start()) {
            OpenAiChatModel model = model(server);
            List<ChatResponse> responses = model.stream(new Prompt("replay text")).collectList().block(Duration.ofSeconds(10));

            assertNotNull(responses);
            assertEquals(1, server.requestCount());
            assertEquals(0, server.clientDisconnectCount());
            StringBuilder actual = new StringBuilder();
            for (ChatResponse response : responses) {
                if (response.getResult() != null && response.getResult().getOutput() != null) {
                    String text = response.getResult().getOutput().getText();
                    if (text != null) {
                        actual.append(text);
                    }
                }
            }
            assertEquals(expectedText, actual.toString());
            assertTrue(server.requestBodies().get(0).contains("replay-model"));
        }
    }

    @Test
    void replaysRecordedToolCallStream() throws Exception {
        String sse = loadResource("tool-call.sse");
        try (OpenAiSseReplayServer server = new OpenAiSseReplayServer(List.of(sse), Duration.ZERO, 0).start()) {
            OpenAiChatModel model = model(server);
            List<ChatResponse> responses = model.stream(new Prompt("call a tool")).collectList().block(Duration.ofSeconds(10));

            assertNotNull(responses);
            List<String> names = new ArrayList<>();
            String finishReason = null;
            for (ChatResponse response : responses) {
                if (response.getResult() == null) {
                    continue;
                }
                AssistantMessage output = response.getResult().getOutput();
                if (output != null && output.getToolCalls() != null) {
                    output.getToolCalls().forEach(tc -> names.add(tc.name()));
                }
                String reason = response.getResult().getMetadata().getFinishReason();
                if (reason != null) {
                    finishReason = reason;
                }
            }
            assertTrue(names.contains("extensionmanager__search_available_extensions"), "tool names=" + names);
            assertEquals("TOOL_CALLS", finishReason);
        }
    }

    @Test
    void downstreamCancelDisconnectsHttpClientFromReplayServer() throws Exception {
        String sse = loadResource("text-long.sse");
        try (OpenAiSseReplayServer server =
                 new OpenAiSseReplayServer(List.of(sse), Duration.ofMillis(40), 0).start()) {
            ChatModel model = model(server);
            CountDownLatch receivedChunks = new CountDownLatch(4);
            AtomicBoolean cancelled = new AtomicBoolean();

            Disposable disposable = model.stream(new Prompt("slow stream"))
                .doOnNext(r -> receivedChunks.countDown())
                .doOnCancel(() -> cancelled.set(true))
                .subscribe();

            try {
                assertTrue(receivedChunks.await(5, TimeUnit.SECONDS));
                disposable.dispose();
                assertTrue(await(() -> cancelled.get()), "Reactor stream was not cancelled");

                boolean disconnectedOnServer = await(() -> server.clientDisconnectCount() > 0);
                System.out.println("[replay-test] upstreamCancelled=" + cancelled.get()
                    + " serverSawDisconnect=" + disconnectedOnServer
                    + " clientDisconnectCount=" + server.clientDisconnectCount());
                assertTrue(disconnectedOnServer, "cancel did not close the upstream HTTP connection on the server within 4s");
            } finally {
                disposable.dispose();
            }
        }
    }

    private static OpenAiChatModel model(OpenAiSseReplayServer server) {
        return OpenAiChatModel.builder()
            .options(OpenAiChatOptions.builder()
                .baseUrl(server.baseUrl())
                .apiKey("sk-replay-test")
                .model("replay-model")
                .timeout(Duration.ofSeconds(20))
                .maxRetries(0)
                .build())
            .httpClientBuilderCustomizers(List.of(cancelOnStreamClose()))
            .build();
    }

    private static OpenAiHttpClientBuilderCustomizer cancelOnStreamClose() {
        return builder -> builder.interceptor(chain -> {
            Response response = chain.proceed(chain.request());
            ResponseBody body = response.body();
            MediaType contentType = body != null ? body.contentType() : null;
            if (body == null || contentType == null || !"event-stream".equals(contentType.subtype())) {
                return response;
            }
            okhttp3.Call call = chain.call();
            ResponseBody wrapped = new ResponseBody() {
                @Override
                public MediaType contentType() {
                    return contentType;
                }

                @Override
                public long contentLength() {
                    return body.contentLength();
                }

                @Override
                public BufferedSource source() {
                    return body.source();
                }

                @Override
                public void close() {
                    call.cancel();
                }
            };
            return response.newBuilder().body(wrapped).build();
        });
    }

    private static String loadResource(String name) throws IOException {
        try (InputStream in = OpenAiSseReplayServerTest.class.getResourceAsStream("/replay/" + name)) {
            assertNotNull(in, "missing resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static String expectedText(String sse) {
        StringBuilder sb = new StringBuilder();
        for (String line : sse.replace("\r\n", "\n").split("\n")) {
            if (!line.startsWith("data: ") || line.contains("[DONE]")) {
                continue;
            }
            JsonNode root = JSON.readTree(line.substring(6));
            JsonNode choices = root.get("choices");
            if (choices == null || choices.isEmpty()) {
                continue;
            }
            JsonNode content = choices.get(0).path("delta").get("content");
            if (content != null && !content.isNull()) {
                sb.append(content.asString());
            }
        }
        return sb.toString();
    }

    private static boolean await(java.util.function.BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 4000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(40);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }
}
