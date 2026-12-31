package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.domain.SessionMetadata;
import cn.procsl.ping.boot.agent.session.domain.StoredSessionEvent;
import cn.procsl.ping.boot.agent.session.repository.SessionMetadataLockRepository;
import cn.procsl.ping.boot.agent.session.value.SessionSpecification;
import cn.procsl.ping.boot.agent.tool.AgentToolRegistry;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import lombok.NonNull;
import okhttp3.MediaType;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatProperties;
import org.springframework.ai.model.openai.autoconfigure.OpenAiConnectionDetails;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.http.okhttp.OpenAiHttpClientBuilderCustomizer;
import org.springframework.ai.openai.http.okhttp.SpringAiOpenAiHttpClient;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SessionRuntimeRegistry {

    private final Map<String, SessionRuntime> runtimes = new ConcurrentHashMap<>();
    private final SessionService sessionService;
    private final SessionRepositoryAdapter sessionRepository;
    private final ChatClient chatClient;
    private final AgentToolRegistry toolRegistry;

    @Autowired
    public SessionRuntimeRegistry(JpaRepository<SessionMetadata, String> metadataJpa,
                                  SessionMetadataLockRepository metadataLocks,
                                  JpaRepository<StoredSessionEvent, String> eventJpa,
                                  JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa,
                                  JsonMapper json,
                                  PlatformTransactionManager transactionManager,
                                  OpenAiConnectionDetails connectionDetails,
                                  OpenAiChatProperties chatProperties,
                                  AgentToolRegistry toolRegistry) {
        this(metadataJpa, metadataLocks, eventJpa, eventSpecJpa, json, transactionManager,
            OpenAiChatModel.builder()
                .options(OpenAiChatOptions.builder()
                    .baseUrl(connectionDetails.getBaseUrl())
                    .apiKey(connectionDetails.getApiKey())
                    .model(chatProperties.getModel())
                    .build())
                .httpClientBuilderCustomizers(List.of(new OpenAiStreamCancelCustomizer()))
                .build(), toolRegistry);
    }

    SessionRuntimeRegistry(JpaRepository<SessionMetadata, String> metadataJpa,
                           SessionMetadataLockRepository metadataLocks,
                           JpaRepository<StoredSessionEvent, String> eventJpa,
                           JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa,
                           JsonMapper json,
                           PlatformTransactionManager transactionManager,
                           ChatModel chatModel) {
        this(metadataJpa, metadataLocks, eventJpa, eventSpecJpa, json, transactionManager, chatModel, new AgentToolRegistry(List.of()));
    }

    SessionRuntimeRegistry(JpaRepository<SessionMetadata, String> metadataJpa,
                           SessionMetadataLockRepository metadataLocks,
                           JpaRepository<StoredSessionEvent, String> eventJpa,
                           JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa,
                           JsonMapper json,
                           PlatformTransactionManager transactionManager,
                           ChatModel chatModel, AgentToolRegistry toolRegistry) {
        SessionRepositoryAdapter sessionRepository = new SessionRepositoryAdapter(
            metadataJpa, metadataLocks, eventJpa, eventSpecJpa, json, transactionManager);
        this.sessionRepository = sessionRepository;
        this.toolRegistry = toolRegistry;
        this.sessionService = DefaultSessionService.builder()
            .sessionRepository(sessionRepository)
            .defaultTimeToLive(Duration.ofDays(30))
            .build();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, metadata) -> metadata != null && metadata.requiresConfirmation())
            .maxCallsPerTool(100)
            .maxTotalToolCalls(100)
            .toolExecutionExceptionProcessor(exception -> exception.getMessage() != null
                ? exception.getMessage() : "工具执行失败: " + exception.getToolDefinition().name())
            .resolutionFallbackEnabled(false)
            .build();
        this.chatClient = ChatClient.builder(chatModel)
            .defaultAdvisors(TurnAdvisors.builder(this.sessionService)
                .toolCallingManager(manager).stoppable(true).build())
            .defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(manager).build())
            .build();
    }

    public SessionRuntime open(String sessionId, SessionSpecification specification) {
        List<ToolCallback> tools = this.toolRegistry.forWorkspace(specification.workspace()).callbacks();
        return this.runtimes.computeIfAbsent(sessionId, id -> new SessionRuntime(
            id, this.sessionService, this.sessionRepository, this.chatClient, specification, tools));
    }

    public Optional<String> latestSessionId(Workspace workspace) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        List<Session> sessions = this.sessionRepository.findByMetadata(
            SessionRuntime.METADATA_WORKSPACE_ID, workspace.id());
        return sessions.isEmpty() ? Optional.empty() : Optional.of(sessions.getLast().id());
    }

    static final class OpenAiStreamCancelCustomizer implements OpenAiHttpClientBuilderCustomizer {

        @Override
        public void customize(SpringAiOpenAiHttpClient.Builder builder) {
            builder.interceptor(chain -> {
                Response response = chain.proceed(chain.request());
                ResponseBody body = response.body();
                MediaType contentType = body != null ? body.contentType() : null;
                if (body == null || contentType == null || !"event-stream".equals(contentType.subtype())) {
                    return response;
                }
                okhttp3.Call call = chain.call();
                ResponseBody wrapped = new ResponseBody() {
                    @Override
                    public MediaType contentType() {
                        return contentType;
                    }

                    @Override
                    public long contentLength() {
                        return body.contentLength();
                    }

                    @Override
                    public @NonNull BufferedSource source() {
                        return body.source();
                    }

                    @Override
                    public void close() {
                        call.cancel();
                    }
                };
                return response.newBuilder().body(wrapped).build();
            });
        }
    }
}
