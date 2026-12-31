package cn.procsl.ping.boot.agent.model;

import com.anthropic.models.messages.OutputConfig;
import org.springframework.ai.anthropic.AnthropicChatModel;
import org.springframework.ai.anthropic.AnthropicChatOptions;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicChatProperties;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicConnectionProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Locale;

@Component
public class AnthropicModelProvider implements AgentModelProvider {

    private final AnthropicConnectionProperties connectionProperties;
    private final AnthropicChatProperties chatProperties;
    private volatile AnthropicChatModel chatModel;

    @Autowired
    public AnthropicModelProvider(AnthropicConnectionProperties connectionProperties,
                                  AnthropicChatProperties chatProperties) {
        this.connectionProperties = connectionProperties;
        this.chatProperties = chatProperties;
    }

    @Override
    public String id() {
        return "anthropic";
    }

    @Override
    public ChatModel chatModel() {
        AnthropicChatModel current = this.chatModel;
        if (current == null) {
            synchronized (this) {
                current = this.chatModel;
                if (current == null) {
                    current = AnthropicChatModel.builder()
                        .options((AnthropicChatOptions) this.options(ModelSelection.empty()))
                        .build();
                    this.chatModel = current;
                }
            }
        }
        return current;
    }

    @Override
    public ChatOptions options(ModelSelection selection) {
        AnthropicChatOptions.Builder builder = this.chatProperties.toOptions().mutate();
        if (StringUtils.hasText(this.connectionProperties.getApiKey())) {
            builder.apiKey(this.connectionProperties.getApiKey());
        }
        if (StringUtils.hasText(this.connectionProperties.getBaseUrl())) {
            builder.baseUrl(this.connectionProperties.getBaseUrl());
        }
        if (this.connectionProperties.getTimeout() != null) {
            builder.timeout(this.connectionProperties.getTimeout());
        }
        if (this.connectionProperties.getMaxRetries() != null) {
            builder.maxRetries(this.connectionProperties.getMaxRetries());
        }
        if (this.connectionProperties.getProxy() != null) {
            builder.proxy(this.connectionProperties.getProxy());
        }
        if (!this.connectionProperties.getCustomHeaders().isEmpty()) {
            builder.customHeaders(this.connectionProperties.getCustomHeaders());
        }
        if (StringUtils.hasText(selection.model())) {
            builder.model(selection.model());
        } else if (!StringUtils.hasText(this.chatProperties.getModel())) {
            builder.model(AnthropicChatOptions.DEFAULT_MODEL);
        }
        if (StringUtils.hasText(selection.reasoningEffort())) {
            builder.effort(effort(selection.reasoningEffort()));
        }
        return builder.build();
    }

    private static OutputConfig.Effort effort(String value) {
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        if ("minimal".equals(normalized)) {
            normalized = "low";
        }
        OutputConfig.Effort effort = OutputConfig.Effort.of(normalized);
        if (!effort.isValid()) {
            throw new IllegalArgumentException("Anthropic 不支持的推理强度: " + value);
        }
        return effort;
    }
}
