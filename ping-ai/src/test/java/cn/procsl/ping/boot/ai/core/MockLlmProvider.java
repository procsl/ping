package cn.procsl.ping.boot.ai.core;

import org.junit.jupiter.api.Assumptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public enum MockLlmProvider {

    SONDAHUB("https://api.sondahub.com/v1", "sk-sondahub"),
    FUNAPI("https://funapi.dev/api/llm/v1", "demo-key"),
    LLM_MOCK("https://api.llm-mock.dev/openai/v1", "sk-mock-key-01");

    private static final Set<MockLlmProvider> VERIFIED = ConcurrentHashMap.newKeySet();
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(5);

    private final String baseUrl;
    private final String apiKey;

    MockLlmProvider(String baseUrl, String apiKey) {
        this.baseUrl = baseUrl;
        this.apiKey = apiKey;
    }

    public OpenAiChatModel chatModel(String model, Duration timeout) {
        return chatModel(model, timeout, Map.of());
    }

    public OpenAiChatModel chatModel(String model, Duration timeout, Map<String, String> headers) {
        return OpenAiChatModel.builder()
            .options(OpenAiChatOptions.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .model(model)
                .maxRetries(0)
                .timeout(timeout)
                .customHeaders(headers)
                .build())
            .build();
    }

    public void assumeAvailable() {
        if (VERIFIED.contains(this)) {
            return;
        }
        String body;
        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(PROBE_TIMEOUT);
            factory.setReadTimeout(PROBE_TIMEOUT);
            body = RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build()
                .get()
                .uri("/models")
                .retrieve()
                .body(String.class);
        } catch (Exception error) {
            Assumptions.abort("外部 mock 服务不可达，跳过 " + name() + ": " + error.getMessage());
            return;
        }
        Assumptions.assumeTrue(body != null && body.contains("\"data\""),
            () -> "外部 mock 服务未返回模型目录，跳过: " + name());
        VERIFIED.add(this);
    }

    public static String sondahub(String directive) {
        return directive + " 请用一句话回答。";
    }
}
