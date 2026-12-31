package cn.procsl.ping.boot.agent.model;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.ollama.autoconfigure.OllamaChatProperties;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.ai.ollama.api.OllamaApi;
import org.springframework.ai.ollama.api.OllamaChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.Locale;

@Component
public class OllamaModelProvider implements AgentModelProvider {

    private final OllamaApi ollamaApi;
    private final OllamaChatProperties chatProperties;
    private volatile OllamaChatModel chatModel;

    @Autowired
    public OllamaModelProvider(OllamaApi ollamaApi, OllamaChatProperties chatProperties) {
        this.ollamaApi = ollamaApi;
        this.chatProperties = chatProperties;
    }

    @Override
    public String id() {
        return "ollama";
    }

    @Override
    public ChatModel chatModel() {
        OllamaChatModel current = this.chatModel;
        if (current == null) {
            synchronized (this) {
                current = this.chatModel;
                if (current == null) {
                    current = OllamaChatModel.builder()
                        .ollamaApi(this.ollamaApi)
                        .options((OllamaChatOptions) this.options(ModelSelection.empty()))
                        .build();
                    this.chatModel = current;
                }
            }
        }
        return current;
    }

    @Override
    public ChatOptions options(ModelSelection selection) {
        OllamaChatOptions.Builder builder = this.chatProperties.toOptions().mutate();
        if (StringUtils.hasText(selection.model())) {
            builder.model(selection.model());
        }
        if (StringUtils.hasText(selection.reasoningEffort())) {
            switch (selection.reasoningEffort().toLowerCase(Locale.ROOT)) {
                case "minimal", "low" -> builder.thinkLow();
                case "medium" -> builder.thinkMedium();
                case "high" -> builder.thinkHigh();
                default -> throw new IllegalArgumentException(
                    "Ollama 不支持的推理强度: " + selection.reasoningEffort());
            }
        }
        return builder.build();
    }
}
