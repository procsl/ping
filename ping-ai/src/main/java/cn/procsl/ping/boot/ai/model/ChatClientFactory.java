package cn.procsl.ping.boot.ai.model;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.tool.ToolCallingManagerProvider;
import cn.procsl.ping.boot.ai.tool.ToolEventManager;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;

import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.util.StringUtils;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Sinks;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** 按 Agent 绑定的模型、系统提示词与工具确认设置装配 ChatClient，并缓存动态模型实例。 */
@Component
public class ChatClientFactory {

    public static final String DEFAULT_SYSTEM_PROMPT =
        "你是一个简洁的工具型 Agent，需要时调用工具，回答使用中文。";

    private final ChatModel defaultModel;
    private final ModelConfigService models;
    private final SessionService sessions;
    private final ToolCallingManagerProvider managerProvider;
    private final ToolCallingManager fixedManager;
    private final List<ToolCallback> toolCallbacks;
    private final Map<ModelKey, ChatModel> modelCache = new ConcurrentHashMap<>();
    private final Map<String, ChatModel> defaultModelCache = new ConcurrentHashMap<>();

    @Autowired
    public ChatClientFactory(ChatModel defaultModel, ModelConfigService models,
                             SessionService sessions, ToolRegistry registry,
                             ToolCallingManagerProvider managerProvider) {
        this.defaultModel = Objects.requireNonNull(defaultModel, "chatModel 不能为空");
        this.models = models;
        this.sessions = Objects.requireNonNull(sessions, "sessionService 不能为空");
        this.managerProvider = Objects.requireNonNull(managerProvider,
            "toolCallingManagerProvider 不能为空");
        this.fixedManager = null;
        this.toolCallbacks = Objects.requireNonNull(registry, "toolRegistry 不能为空").callbacks();
    }

    public ChatClientFactory(ChatModel defaultModel, ModelConfigService models,
                             SessionService sessions, ToolCallingManager fixedManager,
                             List<ToolCallbackProvider> providers) {
        this.defaultModel = Objects.requireNonNull(defaultModel, "chatModel 不能为空");
        this.models = models;
        this.sessions = Objects.requireNonNull(sessions, "sessionService 不能为空");
        this.managerProvider = null;
        this.fixedManager = Objects.requireNonNull(fixedManager, "tools 不能为空");
        this.toolCallbacks = callbacks(providers);
    }

    public ChatClient create(AgentConfig agent) {
        return create(agent, Map.of(), null);
    }

    public ChatClient create(AgentConfig agent, Map<String, Boolean> toolConfirmations) {
        return create(agent, toolConfirmations, null);
    }

    public ChatClient create(AgentConfig agent, Map<String, Boolean> toolConfirmations,
                             Sinks.Many<StreamEvent> toolEvents) {
        return create(agent, null, null, toolConfirmations, toolEvents);
    }

    public ChatClient create(AgentConfig agent, Long modelIdOverride,
                             String reasoningEffort,
                             Map<String, Boolean> toolConfirmations,
                             Sinks.Many<StreamEvent> toolEvents) {
        return create(agent, modelIdOverride, null, reasoningEffort, toolConfirmations, toolEvents);
    }

    public ChatClient create(AgentConfig agent, Long modelIdOverride,
                             String modelNameOverride,
                             String reasoningEffort,
                             Map<String, Boolean> toolConfirmations,
                             Sinks.Many<StreamEvent> toolEvents) {
        return create(agent, modelIdOverride, modelNameOverride, reasoningEffort,
            ToolPermissionPolicy.fromConfirmations(toolConfirmations), toolEvents);
    }

    public ChatClient create(AgentConfig agent, ToolPermissionPolicy permissionPolicy,
                             Sinks.Many<StreamEvent> toolEvents) {
        return create(agent, null, null, null, permissionPolicy, toolEvents);
    }

    public ChatClient create(AgentConfig agent, Long modelIdOverride,
                             String modelNameOverride,
                             String reasoningEffort,
                             ToolPermissionPolicy permissionPolicy,
                             Sinks.Many<StreamEvent> toolEvents) {
        ToolCallingManager manager = toolCallingManager(permissionPolicy, toolEvents);
        return ChatClient.builder(resolveModel(agent, modelIdOverride, modelNameOverride, reasoningEffort))
            .defaultSystem(systemPrompt(agent))
            .defaultTools(toolCallbacks.toArray())
            .defaultAdvisors(TurnAdvisors.builder(sessions)
                .toolCallingManager(manager)
                .sessionAdvisors(session -> session.compaction(
                    new TurnCountTrigger(20),
                    WindowCompactionStrategy.builder().lastTurns(10).build()))
                .build())
            .defaultAdvisors(ToolCallingAdvisor.builder()
                .toolCallingManager(manager)
                .build())
            .build();
    }

    private ToolCallingManager toolCallingManager(ToolPermissionPolicy permissionPolicy,
                                                   Sinks.Many<StreamEvent> toolEvents) {
        ToolPermissionPolicy policy = permissionPolicy == null
            ? ToolPermissionPolicy.fromConfirmations(Map.of()) : permissionPolicy;
        ToolCallingManager manager = fixedManager != null
            ? fixedManager : managerProvider.create(policy.asConfirmationPolicy());
        return toolEvents == null ? manager : new ToolEventManager(manager, toolEvents, policy);
    }

    public static ToolCallConfirmationPolicy confirmationPolicy(Map<String, Boolean> confirmations) {
        return ToolPermissionPolicy.fromConfirmations(confirmations).asConfirmationPolicy();
    }

    private static String systemPrompt(AgentConfig agent) {
        if (agent == null || agent.getSystemPrompt() == null
            || agent.getSystemPrompt().isBlank()) {
            return DEFAULT_SYSTEM_PROMPT;
        }
        return agent.getSystemPrompt();
    }

    public boolean hasModel(Long modelId) {
        return modelId != null && models != null && models.findOrNull(modelId) != null;
    }

    public boolean hasTool(String toolName) {
        return toolName != null && toolCallbacks.stream()
            .anyMatch(callback -> callback.getToolDefinition() != null
                && toolName.equals(callback.getToolDefinition().name()));
    }

    private ChatModel resolveModel(AgentConfig agent, Long modelIdOverride,
                                   String modelNameOverride, String reasoningEffort) {
        Long modelId = modelIdOverride != null
            ? modelIdOverride : (agent == null ? null : agent.getModelId());
        ModelConfig config = models == null || modelId == null
            ? null : models.findOrNull(modelId);
        if (config == null) {
            return defaultModelOverride(modelNameOverride, reasoningEffort);
        }
        String modelName = StringUtils.hasText(modelNameOverride)
            ? modelNameOverride.trim() : config.getModel();
        ModelKey key = new ModelKey(config.getId(), config.getUpdatedAt(),
            config.getBaseUrl(), config.getApiKey(), modelName, config.getTemperature(),
            reasoningEffort);
        modelCache.keySet().removeIf(existing -> Objects.equals(existing.id(), key.id())
            && !existing.equals(key));
        return modelCache.computeIfAbsent(key, ignored -> buildModel(config, modelName, reasoningEffort));
    }

    private ChatModel defaultModelOverride(String modelNameOverride, String reasoningEffort) {
        if (!(defaultModel instanceof OpenAiChatModel openAiModel)
            || !(openAiModel.getOptions() instanceof OpenAiChatOptions options)) {
            return defaultModel;
        }
        if (!StringUtils.hasText(modelNameOverride) && !StringUtils.hasText(reasoningEffort)) {
            return defaultModel;
        }
        String modelPart = StringUtils.hasText(modelNameOverride) ? modelNameOverride.trim() : "";
        String key = modelPart + "|" + (reasoningEffort == null ? "" : reasoningEffort);
        return defaultModelCache.computeIfAbsent(key, ignored -> {
            OpenAiChatOptions.Builder builder = options.mutate();
            if (StringUtils.hasText(modelPart)) {
                builder.model(modelPart);
            }
            if (StringUtils.hasText(reasoningEffort)) {
                builder.reasoningEffort(reasoningEffort);
            }
            return OpenAiChatModel.builder()
                .options(builder.build())
                .httpClientBuilderCustomizers(List.of(new SseCompletionGuard()))
                .build();
        });
    }

    private ChatModel buildModel(ModelConfig config, String modelName, String reasoningEffort) {
        OpenAiChatOptions.Builder builder = OpenAiChatOptions.builder();
        builder.baseUrl(config.getBaseUrl());
        builder.apiKey(config.getApiKey() == null ? "" : config.getApiKey());
        builder.model(modelName);
        builder.temperature(config.getTemperature());
        if (StringUtils.hasText(reasoningEffort)) {
            builder.reasoningEffort(reasoningEffort);
        }
        OpenAiChatOptions options = builder.build();
        OpenAiChatModel.Builder modelBuilder = OpenAiChatModel.builder()
            .options(options)
            .httpClientBuilderCustomizers(List.of(new SseCompletionGuard()));
        if (fixedManager != null) {
            modelBuilder.toolCallingManager(fixedManager);
        }
        return modelBuilder.build();
    }

    private static List<ToolCallback> callbacks(List<ToolCallbackProvider> providers) {
        List<ToolCallback> callbacks = new ArrayList<>();
        if (providers != null) {
            for (ToolCallbackProvider provider : providers) {
                callbacks.addAll(List.of(provider.getToolCallbacks()));
            }
        }
        return List.copyOf(callbacks);
    }

    private record ModelKey(Long id, Instant updatedAt, String baseUrl,
                            String apiKey, String model, Double temperature,
                            String reasoningEffort) {
    }
}
