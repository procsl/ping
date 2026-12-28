package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.domain.JpaSessionRepository;
import cn.procsl.ping.boot.ai.domain.AgentConfig;
import cn.procsl.ping.boot.ai.domain.ModelConfig;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.model.SseCompletionGuard;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.runtime.ModelRef;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.session.RuntimeEnvironment;
import cn.procsl.ping.boot.ai.session.SessionRuntime;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.List;
import java.util.function.BiFunction;

@Configuration(proxyBeanMethods = false)
public class SessionRuntimeConfiguration {

    @Bean
    public ApplicationRunner sessionEventTypeBackfillRunner(SessionRepository repository) {
        return args -> {
            if (repository instanceof JpaSessionRepository jpa) jpa.backfillEventTypes();
        };
    }

    @Bean(name = "sessionRuntime")
    public SessionRuntime sessionRuntime(
        SessionService sessions, SessionRepository repository, TurnService turns, ChatModel defaultModel,
        ModelConfigService modelConfigs, AgentConfigService agents, RuntimeSettingsResolver settings,
        ToolRegistry toolRegistry, MediaFileService mediaFiles, Workspaces workspaces) {

        BiFunction<String, List<PermissionRule>, RuntimeEnvironment> environmentLoader =
            (sessionId, extraRules) -> loadEnvironment(sessionId, extraRules, defaultModel, modelConfigs, agents,
                settings, toolRegistry, workspaces);

        return new SessionRuntime(sessions, repository, turns, settings, environmentLoader,
            () -> workspaces.openDefault().id(), mediaFiles::validateForModel);
    }

    private RuntimeEnvironment loadEnvironment(String sessionId, List<PermissionRule> extraRules,
                                               ChatModel defaultModel, ModelConfigService models,
                                               AgentConfigService agents, RuntimeSettingsResolver settings,
                                               ToolRegistry registry, Workspaces workspaces) {
        RuntimeSnapshot snapshot = settings.resolve(sessionId);
        AgentConfig agent = snapshot.agentId() != null ? agents.findOrNull(snapshot.agentId()) : null;
        ModelRef modelRef = snapshot.modelRef();
        Long configId = modelRef != null && modelRef.configId() != null ? modelRef.configId()
            : agent != null ? agent.getModelId() : null;
        ModelConfig modelConfig = configId != null ? models.findOrNull(configId) : null;
        String modelName = modelRef != null ? modelRef.modelName() : null;
        ChatModel model = modelConfig == null ? defaultModel : buildModel(modelConfig, modelName,
            snapshot.reasoningEffort());

        String systemPrompt = agent != null ? agent.getSystemPrompt() : null;

        Object workspaceRaw = settings.sessionOverrides(sessionId).get(Workspaces.SESSION_WORKSPACE_KEY);
        String workspaceId = workspaceRaw == null ? null : workspaceRaw.toString();
        List<ToolCallback> tools = registry.forWorkspace(workspaces.open(workspaceId)).callbacks();

        List<PermissionRule> rules = new ArrayList<>(snapshot.permissionRules());
        if (extraRules != null) rules.addAll(extraRules);
        ToolPermissionPolicy policy = new ToolPermissionPolicy(rules, snapshot.toolConfirmations());
        return new RuntimeEnvironment(model, systemPrompt, tools, policy);
    }

    private static ChatModel buildModel(ModelConfig config, String modelNameOverride, String reasoningEffort) {
        String modelName = StringUtils.hasText(modelNameOverride) ? modelNameOverride : config.getModel();
        OpenAiChatOptions.Builder options = OpenAiChatOptions.builder()
            .baseUrl(config.getBaseUrl()).apiKey(StringUtils.hasText(config.getApiKey()) ? config.getApiKey() : "magpie").model(modelName);
        if (config.getTemperature() != null) options.temperature(config.getTemperature());
        if (StringUtils.hasText(reasoningEffort)) options.reasoningEffort(reasoningEffort);
        return OpenAiChatModel.builder().options(options.build())
            .httpClientBuilderCustomizers(List.of(new SseCompletionGuard())).build();
    }
}
