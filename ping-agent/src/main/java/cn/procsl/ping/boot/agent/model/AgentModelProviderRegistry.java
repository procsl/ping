package cn.procsl.ping.boot.agent.model;

import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Component
public class AgentModelProviderRegistry {

    private final Map<String, AgentModelProvider> providers;
    private final String defaultProvider;

    @Autowired
    public AgentModelProviderRegistry(List<AgentModelProvider> providers,
                                      @Value("${ping.ai.model.default-provider:openai}") String defaultProvider) {
        Objects.requireNonNull(providers, "providers 不能为空");
        Map<String, AgentModelProvider> byId = new LinkedHashMap<>();
        for (AgentModelProvider provider : providers) {
            Objects.requireNonNull(provider, "provider 不能为空");
            String id = provider.id();
            if (!StringUtils.hasText(id)) {
                throw new IllegalArgumentException("provider id 不能为空");
            }
            if (byId.put(id, provider) != null) {
                throw new IllegalArgumentException("重复的 provider id: " + id);
            }
        }
        this.providers = Map.copyOf(byId);
        this.defaultProvider = StringUtils.hasText(defaultProvider) ? defaultProvider.trim() : "openai";
    }

    public ResolvedModel resolve(ModelSelection selection) {
        Objects.requireNonNull(selection, "model 不能为空");
        String providerId = StringUtils.hasText(selection.provider()) ? selection.provider() : this.defaultProvider;
        AgentModelProvider provider = this.providers.get(providerId);
        if (provider == null) {
            throw new IllegalArgumentException("不支持的模型 Provider: " + providerId
                + "，可用 Provider: " + String.join(", ", this.providers.keySet()));
        }
        ChatOptions options = Objects.requireNonNull(provider.options(selection), "options 不能为空");
        if (!StringUtils.hasText(options.getModel())) {
            throw new IllegalArgumentException("模型名称不能为空，Provider: " + providerId);
        }
        return new ResolvedModel(providerId, options.getModel(), selection.reasoningEffort(),
            provider.chatModel(), options);
    }

    public List<String> providerIds() {
        return List.copyOf(this.providers.keySet());
    }

    public String defaultProvider() {
        return this.defaultProvider;
    }
}
