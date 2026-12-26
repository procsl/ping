package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.model.SseCompletionGuard;

import org.junit.jupiter.api.Assumptions;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.io.InputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.time.Duration;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

public enum MockLlmProvider {

    SONDAHUB("https://api.sondahub.com/v1", "sk-sondahub"),
    FUNAPI("https://funapi.dev/api/llm/v1", "demo-key"),
    LLM_MOCK("https://api.llm-mock.dev/openai/v1", "sk-mock-key-01");

    private static final Set<MockLlmProvider> VERIFIED = ConcurrentHashMap.newKeySet();
    private static final Duration PROBE_TIMEOUT = Duration.ofSeconds(8);
    private static final int PROBE_ATTEMPTS = 3;
    private static final Proxy PROXY = loadProxy();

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
        return chatModel(model, timeout, headers, 0);
    }

    public OpenAiChatModel chatModel(String model, Duration timeout, Map<String, String> headers,
                                     int maxRetries) {
        return OpenAiChatModel.builder()
            .options(OpenAiChatOptions.builder()
                .baseUrl(baseUrl)
                .apiKey(apiKey)
                .model(model)
                .maxRetries(maxRetries)
                .timeout(timeout)
                .customHeaders(headers)
                .build())
            .httpClientBuilderCustomizers(java.util.List.of(
                new cn.procsl.ping.boot.ai.model.SseCompletionGuard(),
                builder -> {
                    if (PROXY != null) {
                        builder.proxy(PROXY);
                    }
                }))
            .build();
    }

    public void assumeAvailable() {
        if (VERIFIED.contains(this)) {
            return;
        }
        for (int attempt = 1; attempt <= PROBE_ATTEMPTS; attempt++) {
            String body = probe();
            if (body != null && body.contains("\"data\"")) {
                VERIFIED.add(this);
                return;
            }
        }
        Assumptions.abort("外部 mock 服务不可达，跳过 " + name());
    }

    private String probe() {
        try {
            SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
            factory.setConnectTimeout(PROBE_TIMEOUT);
            factory.setReadTimeout(PROBE_TIMEOUT);
            if (PROXY != null) {
                factory.setProxy(PROXY);
            }
            return RestClient.builder()
                .baseUrl(baseUrl)
                .requestFactory(factory)
                .defaultHeader("Authorization", "Bearer " + apiKey)
                .build()
                .get()
                .uri("/models")
                .retrieve()
                .body(String.class);
        } catch (Exception error) {
            return null;
        }
    }

    public static String sondahub(String directive) {
        return directive + " 请用一句话回答。";
    }

    private static Proxy loadProxy() {
        Properties properties = new Properties();
        try (InputStream in = MockLlmProvider.class.getResourceAsStream("/application-mock.properties")) {
            if (in != null) {
                properties.load(in);
            }
        } catch (Exception ignored) {
        }
        String host = System.getProperty("ping.ai.mock.proxy-host",
            properties.getProperty("ping.ai.mock.proxy-host", "")).trim();
        String portValue = System.getProperty("ping.ai.mock.proxy-port",
            properties.getProperty("ping.ai.mock.proxy-port", "0")).trim();
        if (host.isEmpty() || "direct".equalsIgnoreCase(host)) {
            return null;
        }
        int port;
        try {
            port = Integer.parseInt(portValue);
        } catch (NumberFormatException error) {
            return null;
        }
        return port > 0 ? new Proxy(Proxy.Type.HTTP, new InetSocketAddress(host, port)) : null;
    }
}
