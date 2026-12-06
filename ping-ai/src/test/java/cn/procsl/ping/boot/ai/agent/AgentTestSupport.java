package cn.procsl.ping.boot.ai.agent;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionService;

import java.time.Duration;

/** 测试装配：把模型 base-url 指向录制/重放服务。 */
final class AgentTestSupport {

    private AgentTestSupport() {
    }

    static AgentService agent(String baseUrl) {
        return agent(baseUrl, new CurrentTimeTool());
    }

    static AgentService agent(String baseUrl, CurrentTimeTool tool) {
        return new AgentService(model(baseUrl), sessions(), tool,
            ToolCallingManager.builder().build());
    }

    static OpenAiChatModel model(String baseUrl) {
        ClientOptions options = ClientOptions.builder()
            .httpClient(SpringAiOpenAiHttpClient.builder().build())
            .baseUrl(baseUrl)
            .apiKey("test")
            .maxRetries(0)
            .build();
        OpenAIClient client = new OpenAIClientImpl(options);
        return OpenAiChatModel.builder()
            .openAiClient(client)
            .openAiClientAsync(client.async())
            .options(OpenAiChatOptions.builder()
                .model("workbuddy-ai/hy4flash-free")
                .streamUsage(true)
                .build())
            .build();
    }

    static SessionService sessions() {
        return DefaultSessionService.builder()
            .sessionRepository(InMemorySessionRepository.builder().build())
            .defaultTimeToLive(Duration.ofDays(1))
            .build();
    }
}
