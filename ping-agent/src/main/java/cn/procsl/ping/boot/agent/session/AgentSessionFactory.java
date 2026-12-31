package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.model.AgentModelProvider;
import cn.procsl.ping.boot.agent.model.AgentModelProviderRegistry;
import cn.procsl.ping.boot.agent.model.ModelSelection;
import cn.procsl.ping.boot.agent.model.ResolvedModel;
import cn.procsl.ping.boot.agent.session.domain.SessionMetadata;
import cn.procsl.ping.boot.agent.session.domain.StoredSessionEvent;
import cn.procsl.ping.boot.agent.session.repository.SessionMetadataLockRepository;
import cn.procsl.ping.boot.agent.tool.AgentToolRegistry;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import jakarta.annotation.PreDestroy;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.util.StringUtils;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class AgentSessionFactory {

    private final SessionRepositoryAdapter sessionRepository;
    private final SessionStreamBroker streamBroker;
    private final SessionService sessionService;
    private final AgentModelProviderRegistry modelProviders;
    private final AgentToolRegistry toolRegistry;
    private final ToolCallingManager toolCallingManager;
    private final ConcurrentHashMap<String, ChatClient> chatClients = new ConcurrentHashMap<>();

    @Autowired
    public AgentSessionFactory(JpaRepository<SessionMetadata, String> metadataJpa,
                               SessionMetadataLockRepository metadataLocks,
                               JpaRepository<StoredSessionEvent, String> eventJpa,
                               JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa,
                               JsonMapper json,
                               PlatformTransactionManager transactionManager,
                               AgentToolRegistry toolRegistry,
                               AgentModelProviderRegistry modelProviders) {
        SessionRepositoryAdapter repository = new SessionRepositoryAdapter(
            metadataJpa, metadataLocks, eventJpa, eventSpecJpa, json, transactionManager);
        this.sessionRepository = repository;
        this.streamBroker = new SessionStreamBroker(repository);
        repository.setCommittedConsumer(this.streamBroker::publishCommitted);
        this.toolRegistry = Objects.requireNonNull(toolRegistry, "toolRegistry 不能为空");
        this.modelProviders = Objects.requireNonNull(modelProviders, "modelProviders 不能为空");
        this.sessionService = DefaultSessionService.builder()
            .sessionRepository(repository)
            .defaultTimeToLive(Duration.ofDays(30))
            .build();
        this.toolCallingManager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, metadata) -> metadata != null && metadata.requiresConfirmation())
            .maxCallsPerTool(100)
            .maxTotalToolCalls(100)
            .toolExecutionExceptionProcessor(exception -> exception.getMessage() != null
                ? exception.getMessage() : "工具执行失败: " + exception.getToolDefinition().name())
            .resolutionFallbackEnabled(false)
            .build();
    }

    AgentSessionFactory(JpaRepository<SessionMetadata, String> metadataJpa,
                        SessionMetadataLockRepository metadataLocks,
                        JpaRepository<StoredSessionEvent, String> eventJpa,
                        JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa,
                        JsonMapper json,
                        PlatformTransactionManager transactionManager,
                        ChatModel chatModel) {
        this(metadataJpa, metadataLocks, eventJpa, eventSpecJpa, json, transactionManager,
            new AgentToolRegistry(List.of()), testProviders(chatModel));
    }

    AgentSessionFactory(JpaRepository<SessionMetadata, String> metadataJpa,
                        SessionMetadataLockRepository metadataLocks,
                        JpaRepository<StoredSessionEvent, String> eventJpa,
                        JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa,
                        JsonMapper json,
                        PlatformTransactionManager transactionManager,
                        ChatModel chatModel, AgentToolRegistry toolRegistry) {
        this(metadataJpa, metadataLocks, eventJpa, eventSpecJpa, json, transactionManager,
            toolRegistry, testProviders(chatModel));
    }

    public AgentSession create(String sessionId, Workspace workspace, ModelSelection model, String title) {
        Objects.requireNonNull(sessionId, "sessionId 不能为空");
        Objects.requireNonNull(workspace, "workspace 不能为空");
        Objects.requireNonNull(model, "model 不能为空");
        ResolvedModel resolved = this.modelProviders.resolve(model);
        List<ToolCallback> tools = this.toolRegistry.forWorkspace(workspace).callbacks();
        ChatClient client = this.chatClients.computeIfAbsent(resolved.provider(),
            id -> this.buildChatClient(resolved.chatModel()));
        return AgentSession.create(sessionId, this.sessionService, this.sessionRepository, this.streamBroker,
            client, workspace, resolved.options(), resolved.provider(), resolved.reasoningEffort(), title, tools);
    }

    @PreDestroy
    public void shutdown() {
        this.streamBroker.closeAll();
    }

    private ChatClient buildChatClient(ChatModel chatModel) {
        return ChatClient.builder(chatModel)
            .defaultAdvisors(TurnAdvisors.builder(this.sessionService)
                .toolCallingManager(this.toolCallingManager).stoppable(true).build())
            .defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(this.toolCallingManager).build())
            .build();
    }

    private static AgentModelProviderRegistry testProviders(ChatModel chatModel) {
        AgentModelProvider provider = new AgentModelProvider() {
            @Override
            public String id() {
                return "openai";
            }

            @Override
            public ChatModel chatModel() {
                return chatModel;
            }

            @Override
            public ChatOptions options(ModelSelection selection) {
                String model = StringUtils.hasText(selection.model()) ? selection.model() : "test-model";
                ChatOptions.Builder<?> builder = ChatOptions.builder();
                builder.model(model);
                return builder.build();
            }
        };
        return new AgentModelProviderRegistry(List.of(provider), "openai");
    }
}
