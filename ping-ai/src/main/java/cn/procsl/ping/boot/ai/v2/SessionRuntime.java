package cn.procsl.ping.boot.ai.v2;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.v2.input.ConfigureInput;
import cn.procsl.ping.boot.ai.v2.input.SessionInput;
import cn.procsl.ping.boot.ai.v2.input.SessionSpec;
import cn.procsl.ping.boot.ai.v2.internal.context.SessionContexts;
import cn.procsl.ping.boot.ai.v2.internal.inbox.InboxQueue;
import cn.procsl.ping.boot.ai.v2.internal.query.SessionQueries;
import cn.procsl.ping.boot.ai.v2.internal.runtime.SessionCoordinator;
import cn.procsl.ping.boot.ai.v2.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.v2.internal.turn.TurnExecutor;
import cn.procsl.ping.boot.ai.v2.output.Cursor;
import cn.procsl.ping.boot.ai.v2.output.HistoryPage;
import cn.procsl.ping.boot.ai.v2.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.v2.output.StreamEvent;
import cn.procsl.ping.boot.ai.v2.output.SubmissionAck;
import jakarta.annotation.PreDestroy;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

public class SessionRuntime {

    private final SessionCoordinator coordinator;
    private final SessionQueries queries;

    public SessionRuntime(SessionService sessions, SessionRepository repository, TurnService turns,
                          RuntimeSettingsResolver settings,
                          BiFunction<String, List<PermissionRule>, RuntimeEnvironment> environmentLoader,
                          Supplier<String> defaultWorkspaceSupplier,
                          Function<List<String>, List<String>> fileValidator) {
        SessionStore store = new SessionStore(sessions, repository);
        InboxQueue inbox = new InboxQueue(sessions);
        SessionContexts contexts = new SessionContexts(settings, environmentLoader, defaultWorkspaceSupplier, fileValidator);
        TurnExecutor executor = new TurnExecutor(sessions);
        this.coordinator = new SessionCoordinator(store, inbox, contexts, turns, executor);
        this.queries = new SessionQueries(store, inbox, contexts, turns, coordinator);
    }

    public SessionRuntime(SessionService sessions, SessionRepository repository, TurnService turns,
                          ChatModel chatModel, RuntimeSettingsResolver settings,
                          List<ToolCallback> toolCallbacks, cn.procsl.ping.boot.ai.media.MediaFileService mediaFiles) {
        this(sessions, repository, turns, settings, testEnvironment(chatModel, settings, toolCallbacks),
            null, files -> files);
    }

    private static BiFunction<String, List<PermissionRule>, RuntimeEnvironment> testEnvironment(
        ChatModel model, RuntimeSettingsResolver settings, List<ToolCallback> tools) {
        List<ToolCallback> safeTools = tools == null ? List.of() : List.copyOf(tools);
        return (sessionId, extraRules) -> {
            RuntimeSnapshot snapshot = settings.resolve(sessionId);
            List<PermissionRule> rules = new java.util.ArrayList<>(snapshot.permissionRules());
            if (extraRules != null) rules.addAll(extraRules);
            return new RuntimeEnvironment(model, null, safeTools,
                new ToolPermissionPolicy(rules, snapshot.toolConfirmations()));
        };
    }

    public SessionSnapshot create(SessionSpec spec) {
        return queries.snapshot(coordinator.create(spec));
    }

    public SubmissionAck submit(String sessionId, SessionInput input) {
        return coordinator.submit(sessionId, input);
    }

    public Flux<StreamEvent<?>> stream(String sessionId) {
        return coordinator.stream(sessionId);
    }

    public HistoryPage history(String sessionId, Cursor cursor, int limit) {
        return queries.history(sessionId, cursor, limit);
    }

    public SessionSnapshot snapshot(String sessionId) {
        return queries.snapshot(sessionId);
    }

    public SubmissionAck update(String sessionId, ConfigureInput patch) {
        return submit(sessionId, SessionInput.configure(patch));
    }

    @PreDestroy
    public void close() {
        coordinator.close();
    }
}
