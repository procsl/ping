package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionSpecification;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SessionRuntimeFactory {

    private final Map<String, SessionRuntime> runtimes = new ConcurrentHashMap<>();
    private final SessionService sessionService;
    private final ChatClient chatClient;

    public SessionRuntimeFactory(JpaRepository<HistoryMate, String> mateJpa,
                                 JpaRepository<HistoryEvent, String> eventJpa,
                                 JpaSpecificationExecutor<HistoryEvent> eventSpecJpa,
                                 JsonMapper json,
                                 PlatformTransactionManager transactionManager,
                                 ChatModel chatModel) {
        SessionRepositoryAdapter sessionRepository = new SessionRepositoryAdapter(
            mateJpa, eventJpa, eventSpecJpa, json, transactionManager);
        this.sessionService = DefaultSessionService.builder()
            .sessionRepository(sessionRepository)
            .defaultTimeToLive(Duration.ofDays(30))
            .build();
        this.chatClient = ChatClient.builder(chatModel)
            .defaultAdvisors(TurnAdvisors.builder(this.sessionService).stoppable(true).build())
            .build();
    }

    public SessionRuntime open(String sessionId, SessionSpecification specification) {
        return this.runtimes.computeIfAbsent(sessionId, id -> new SessionRuntime(id, this.sessionService, this.chatClient, specification));
    }
}
