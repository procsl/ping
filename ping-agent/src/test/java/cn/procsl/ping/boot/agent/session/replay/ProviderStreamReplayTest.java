package cn.procsl.ping.boot.agent.session.replay;

import cn.procsl.ping.boot.agent.model.AgentModelProviderRegistry;
import cn.procsl.ping.boot.agent.model.AnthropicModelProvider;
import cn.procsl.ping.boot.agent.model.ModelSelection;
import cn.procsl.ping.boot.agent.model.OllamaModelProvider;
import cn.procsl.ping.boot.agent.model.OpenAiModelProvider;
import cn.procsl.ping.boot.agent.model.ResolvedModel;
import org.junit.jupiter.api.Test;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicChatProperties;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicConnectionProperties;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.ollama.autoconfigure.OllamaThinkProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiConnectionDetails;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.ai.ollama.api.ThinkOption;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProviderStreamReplayTest {

    @Test
    void replaysAnthropicTextStream() throws Exception {
        String sse = loadResource("anthropic-text.sse");
        try (ProviderStreamReplayServer server =
                 ProviderStreamReplayServer.sse("/v1/messages", sse, Duration.ZERO).start()) {
            AnthropicModelProvider provider = anthropicProvider(server, "claude-haiku-4-5");
            ChatOptions options = provider.options(ModelSelection.empty());
            List<ChatResponse> responses = provider.chatModel()
                .stream(new Prompt("hi", options))
                .collectList()
                .block(Duration.ofSeconds(10));

            assertNotNull(responses);
            assertEquals(1, server.requestCount());
            assertEquals("ok", textOf(responses));
            assertTrue(server.requestBodies().getFirst().contains("claude-haiku-4-5"));
        }
    }

    @Test
    void replaysAnthropicToolCallStream() throws Exception {
        String sse = loadResource("anthropic-tool-call.sse");
        try (ProviderStreamReplayServer server =
                 ProviderStreamReplayServer.sse("/v1/messages", sse, Duration.ZERO).start()) {
            AnthropicModelProvider provider = anthropicProvider(server, "claude-3-5-sonnet-20241022");
            ChatOptions options = provider.options(ModelSelection.empty());
            List<ChatResponse> responses = provider.chatModel()
                .stream(new Prompt("print hello world", options))
                .collectList()
                .block(Duration.ofSeconds(10));

            assertNotNull(responses);
            assertEquals(1, server.requestCount());
            String text = textOf(responses);
            assertTrue(text.contains("hello world"));
            List<AssistantMessage.ToolCall> toolCalls = toolCallsOf(responses);
            assertTrue(toolCalls.stream().anyMatch(call -> "print".equals(call.name())));
            assertTrue(toolCalls.stream().anyMatch(call -> call.arguments().contains("hello world")));
        }
    }

    @Test
    void replaysOllamaNdjsonStream() throws Exception {
        String ndjson = loadResource("ollama-chat.ndjson");
        try (ProviderStreamReplayServer server =
                 ProviderStreamReplayServer.ndjson("/api/chat", ndjson, Duration.ZERO).start()) {
            OllamaApi api = OllamaApi.builder().baseUrl(server.baseUrl()).build();
            OllamaChatProperties properties = new OllamaChatProperties();
            properties.setModel("llama3.2");
            OllamaModelProvider provider = new OllamaModelProvider(api, properties);
            ChatOptions options = provider.options(ModelSelection.empty());
            List<ChatResponse> responses = provider.chatModel()
                .stream(new Prompt("why is the sky blue?", options))
                .collectList()
                .block(Duration.ofSeconds(10));

            assertNotNull(responses);
            assertEquals(1, server.requestCount());
            assertEquals("The sky", textOf(responses));
            assertTrue(server.requestBodies().getFirst().contains("llama3.2"));
        }
    }

    @Test
    void resolvesProviderDefaultsAndOverrides() {
        AnthropicConnectionProperties connection = new AnthropicConnectionProperties();
        connection.setBaseUrl("http://127.0.0.1:18080");
        connection.setApiKey("sk-ant-test");
        AnthropicChatProperties anthropicProperties = new AnthropicChatProperties();
        anthropicProperties.setModel("claude-default");
        AnthropicModelProvider anthropic = new AnthropicModelProvider(connection, anthropicProperties);

        OllamaApi ollamaApi = OllamaApi.builder().baseUrl("http://127.0.0.1:11434").build();
        OllamaChatProperties ollamaProperties = new OllamaChatProperties();
        ollamaProperties.setModel("llama-default");
        OllamaModelProvider ollama = new OllamaModelProvider(ollamaApi, ollamaProperties);

        OpenAiConnectionDetails connectionDetails = new OpenAiConnectionDetails() {
            @Override
            public String getBaseUrl() {
                return "http://127.0.0.1:18081";
            }

            @Override
            public String getApiKey() {
                return "sk-openai-test";
            }
        };
        OpenAiChatProperties openaiProperties = new OpenAiChatProperties();
        openaiProperties.setModel("gpt-default");
        OpenAiModelProvider openai = new OpenAiModelProvider(connectionDetails, openaiProperties);

        AgentModelProviderRegistry registry = new AgentModelProviderRegistry(
            List.of(openai, anthropic, ollama), "openai");
        ResolvedModel defaultModel = registry.resolve(ModelSelection.empty());
        assertEquals("openai", defaultModel.provider());
        assertEquals("gpt-default", defaultModel.model());

        ResolvedModel anthropicOverride = registry.resolve(
            new ModelSelection("anthropic", "claude-override", "high"));
        assertEquals("anthropic", anthropicOverride.provider());
        assertEquals("claude-override", anthropicOverride.model());
        assertEquals("high", anthropicOverride.reasoningEffort());
        AnthropicChatOptions anthropicOptions = (AnthropicChatOptions) anthropicOverride.options();
        assertEquals("claude-override", anthropicOptions.getModel());
        assertNotNull(anthropicOptions.getOutputConfig());

        ResolvedModel ollamaOverride = registry.resolve(
            new ModelSelection("ollama", "qwen3:8b", "high"));
        OllamaChatOptions ollamaOptions = (OllamaChatOptions) ollamaOverride.options();
        assertEquals("qwen3:8b", ollamaOptions.getModel());
        assertEquals(ThinkOption.ThinkLevel.HIGH, ollamaOptions.getThinkOption());
        assertEquals(OllamaThinkProperties.HIGH.getValue(), ollamaOverride.reasoningEffort());

        OpenAiChatOptions openaiOptions = (OpenAiChatOptions) openai.options(
            new ModelSelection(null, "gpt-override", "minimal"));
        assertEquals("gpt-override", openaiOptions.getModel());
        assertEquals("minimal", openaiOptions.getReasoningEffort());
        assertEquals("http://127.0.0.1:18081", openaiOptions.getBaseUrl());

        assertThrows(IllegalArgumentException.class,
            () -> registry.resolve(new ModelSelection("unknown", "model", null)));
        assertThrows(IllegalArgumentException.class,
            () -> ollama.options(new ModelSelection(null, null, "max")));
        assertThrows(IllegalArgumentException.class,
            () -> anthropic.options(new ModelSelection(null, null, "extreme")));
    }

    private static AnthropicModelProvider anthropicProvider(ProviderStreamReplayServer server, String model) {
        AnthropicConnectionProperties connection = new AnthropicConnectionProperties();
        connection.setBaseUrl(server.baseUrl() + "/");
        connection.setApiKey("sk-ant-replay");
        connection.setMaxRetries(0);
        AnthropicChatProperties properties = new AnthropicChatProperties();
        properties.setModel(model);
        properties.setMaxTokens(256);
        return new AnthropicModelProvider(connection, properties);
    }

    private static String textOf(List<ChatResponse> responses) {
        StringBuilder text = new StringBuilder();
        for (ChatResponse response : responses) {
            if (response.getResult() != null && response.getResult().getOutput() != null) {
                String value = response.getResult().getOutput().getText();
                if (value != null) {
                    text.append(value);
                }
            }
        }
        return text.toString();
    }

    private static List<AssistantMessage.ToolCall> toolCallsOf(List<ChatResponse> responses) {
        List<AssistantMessage.ToolCall> calls = new ArrayList<>();
        for (ChatResponse response : responses) {
            if (response.getResult() != null && response.getResult().getOutput() != null) {
                calls.addAll(response.getResult().getOutput().getToolCalls());
            }
        }
        return calls;
    }

    private static String loadResource(String name) throws IOException {
        try (InputStream in = ProviderStreamReplayTest.class.getResourceAsStream("/replay/" + name)) {
            assertNotNull(in, "missing resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
