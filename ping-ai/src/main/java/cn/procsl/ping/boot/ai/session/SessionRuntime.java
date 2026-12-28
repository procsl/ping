package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.session.command.Approval;
import cn.procsl.ping.boot.ai.session.command.Cancel;
import cn.procsl.ping.boot.ai.session.command.Command;
import cn.procsl.ping.boot.ai.session.command.Configure;
import cn.procsl.ping.boot.ai.session.command.Message;
import cn.procsl.ping.boot.ai.session.command.SessionSpec;
import cn.procsl.ping.boot.ai.session.command.SessionSpec.Origin;
import cn.procsl.ping.boot.ai.session.command.ToolDecision;
import cn.procsl.ping.boot.ai.session.internal.context.SessionSettings;
import cn.procsl.ping.boot.ai.session.internal.inbox.InboxAdvisor;
import cn.procsl.ping.boot.ai.session.internal.query.SessionEventStreamer;
import cn.procsl.ping.boot.ai.session.internal.query.SessionQueries;
import cn.procsl.ping.boot.ai.session.internal.runtime.SessionTurnRunner;
import cn.procsl.ping.boot.ai.session.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.session.output.Cursor;
import cn.procsl.ping.boot.ai.session.output.HistoryPage;
import cn.procsl.ping.boot.ai.session.output.SessionPage;
import cn.procsl.ping.boot.ai.session.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import cn.procsl.ping.boot.ai.session.output.SubmissionAck;
import jakarta.annotation.PreDestroy;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

public class SessionRuntime {

    private final SessionStore store;
    private final SessionSettings settings;
    private final TurnService turns;
    private final SessionTurnRunner turnRunner;
    private final InboxAdvisor inbox;
    private final SessionQueries queries;
    private final SessionEventStreamer streamer;
    private final Function<List<String>, List<String>> fileValidator;
    private final Map<String, SubmissionAck> commandResults = new LinkedHashMap<>(64, 0.75f, true);

    public SessionRuntime(SessionService sessions, SessionRepository repository, TurnService turns,
                          RuntimeSettingsResolver settings,
                          BiFunction<String, List<PermissionRule>, RuntimeEnvironment> environmentLoader,
                          Supplier<String> defaultWorkspaceSupplier,
                          Function<List<String>, List<String>> fileValidator) {
        this.store = new SessionStore(sessions, repository);
        this.settings = new SessionSettings(settings, defaultWorkspaceSupplier);
        this.turns = turns;
        this.turnRunner = new SessionTurnRunner(sessions, turns, this.store, environmentLoader);
        this.inbox = turnRunner.inbox();
        this.queries = new SessionQueries(this.store, inbox, this.settings, turns);
        this.streamer = new SessionEventStreamer(this.store, turnRunner::liveDeltas);
        this.turnRunner.setWakeupListener(streamer::wakeup);
        this.fileValidator = fileValidator;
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
            List<PermissionRule> rules = new ArrayList<>(snapshot.permissionRules());
            if (extraRules != null) rules.addAll(extraRules);
            return new RuntimeEnvironment(model, null, safeTools,
                new ToolPermissionPolicy(rules, snapshot.toolConfirmations()));
        };
    }

    public SessionSnapshot create(SessionSpec spec) {
        SessionSpec value = spec == null ? SessionSpec.of(null) : spec;
        List<SessionEvent> sourceMessages = List.of();
        Map<String, Object> inherited = Map.of();
        String title = value.title();

        Origin origin = value.origin();
        if (origin != null) {
            Session source = store.require(origin.sessionId());
            sourceMessages = store.messagePrefix(origin.sessionId(), origin.userMessageIndex());
            inherited = this.settings.sessionOverrides(origin.sessionId());
            if (!StringUtils.hasText(title)) title = store.branchTitle(source);
        }

        Map<String, Object> initialSettings = this.settings.specSettings(inherited, value);
        String id = store.create(title, value.archived(), sourceMessages);
        try {
            this.settings.writeInitial(id, initialSettings);
        } catch (RuntimeException error) {
            store.deleteQuietly(id);
            this.settings.clearInitial(id);
            throw error;
        }
        return queries.snapshot(id);
    }

    public SessionPage list(int offset, int limit) {
        if (offset < 1 || limit <= 0) throw new IllegalArgumentException("offset 必须 >= 1 且 limit 必须大于 0");
        List<Session> all = new ArrayList<>(store.listAgentSessions());
        all.sort((left, right) -> {
            if (left.createdAt() == null || right.createdAt() == null) return 0;
            return right.createdAt().compareTo(left.createdAt());
        });
        int from = Math.min(all.size(), offset - 1);
        int to = Math.min(all.size(), from + limit);
        List<SessionSnapshot> items = new ArrayList<>();
        for (int i = from; i < to; i++) {
            items.add(queries.snapshot(all.get(i).id()));
        }
        return new SessionPage(all.size(), items);
    }

    public void delete(String sessionId) {
        store.require(sessionId);
        TurnStatus status = turns.status(sessionId);
        if (status != null && status.isRunning()) turns.stop(sessionId, "会话已删除");
        turnRunner.closeSession(sessionId);
        store.deleteQuietly(sessionId);
        settings.clearInitial(sessionId);
    }

    public SubmissionAck submit(String sessionId, Command command) {
        if (command == null) {
            throw new SessionRuntimeException("INVALID_INPUT", "command 不能为空");
        }
        store.require(sessionId);
        if (!StringUtils.hasText(command.commandId())) {
            return dispatchCommand(sessionId, command, UUID.randomUUID().toString());
        }
        String key = sessionId + ":" + command.commandId();
        synchronized (commandResults) {
            SubmissionAck previous = commandResults.get(key);
            if (previous != null) return previous;
            SubmissionAck ack = dispatchCommand(sessionId, command, command.commandId());
            commandResults.put(key, ack);
            while (commandResults.size() > 1000) {
                String eldest = commandResults.keySet().iterator().next();
                commandResults.remove(eldest);
            }
            return ack;
        }
    }

    public Flux<TimelineEvent<?>> stream(String sessionId) {
        return stream(sessionId, null);
    }

    public Flux<TimelineEvent<?>> stream(String sessionId, String cursor) {
        store.require(sessionId);
        return streamer.stream(sessionId, cursor);
    }

    public String latestCursor(String sessionId) {
        store.require(sessionId);
        return String.valueOf(store.latestCursor(sessionId));
    }

    public HistoryPage history(String sessionId, Cursor cursor, int limit) {
        return queries.history(sessionId, cursor, limit);
    }

    public SessionSnapshot snapshot(String sessionId) {
        return queries.snapshot(sessionId);
    }

    public SubmissionAck update(String sessionId, Configure command) {
        return submit(sessionId, Command.configure(command));
    }

    @PreDestroy
    public void close() {
        turnRunner.close();
    }

    private SubmissionAck dispatchCommand(String sessionId, Command command, String commandId) {
        return switch (command) {
            case Message message -> submitMessage(sessionId, message, commandId);
            case Approval approval -> submitApproval(sessionId, approval, commandId);
            case Cancel cancel -> submitCancel(sessionId, cancel, commandId);
            case Configure configure -> submitConfigure(sessionId, configure, commandId);
        };
    }

    private SubmissionAck submitMessage(String sessionId, Message raw, String commandId) {
        Message command = validateMessage(raw.withCommandId(commandId));
        InboxAdvisor.Admission admission = inbox.admit(sessionId, command, isBusy(sessionId));
        if (admission.enqueued()) {
            return SubmissionAck.enqueued(commandId, admission.entry().itemId());
        }
        if (inbox.isPaused(sessionId)) inbox.setPaused(sessionId, false);
        String turnId = turnRunner.startMessage(sessionId, command);
        return SubmissionAck.started(commandId, turnId);
    }

    private SubmissionAck submitApproval(String sessionId, Approval command, String commandId) {
        TurnStatus status = turns.status(sessionId);
        if (status == null || !status.isParked()) {
            throw new SessionRuntimeException("NOT_WAITING_APPROVAL", "会话当前不在等待审批: " + sessionId);
        }
        SessionEvent pending = turns.pendingQuestion(sessionId);
        if (pending == null || !command.questionId().equals(pending.getId())) {
            throw new SessionRuntimeException("APPROVAL_EXPIRED", "审批问题不存在或已失效: " + command.questionId());
        }
        ToolConfirmationQuestion question = ToolConfirmationQuestion.from(pending);
        ToolCallDecisions decisions = toDecisions(question, command.decisions());
        if (inbox.isPaused(sessionId)) inbox.setPaused(sessionId, false);
        String turnId = turnRunner.startApproval(sessionId, decisions);
        return SubmissionAck.started(commandId, turnId);
    }

    private SubmissionAck submitCancel(String sessionId, Cancel command, String commandId) {
        String reason = command.reason() == null || command.reason().isBlank() ? "用户取消" : command.reason();
        if (command.targetItemId() != null && !command.targetItemId().isBlank()) {
            inbox.remove(sessionId, command.targetItemId());
            return SubmissionAck.applied(commandId);
        }

        TurnStatus status = turns.status(sessionId);
        String activeRunId = status == null ? null : status.runId();
        if (status != null && status.isParked()) {
            SessionEvent pending = turns.pendingQuestion(sessionId);
            if (pending != null) turns.resume(sessionId, null, pending.getId(), null);
            turns.stop(sessionId, reason);
        } else if (status != null && status.isRunning()) {
            turns.stop(sessionId, reason);
        }
        inbox.setPaused(sessionId, true);
        if (status != null && status.isRunning()) {
            turnRunner.cancelLocal(sessionId, activeRunId);
        }
        return SubmissionAck.applied(commandId);
    }

    private SubmissionAck submitConfigure(String sessionId, Configure command, String commandId) {
        if (isBusy(sessionId)) {
            throw new SessionRuntimeException("SESSION_BUSY", "会话忙碌时不允许修改运行配置: " + sessionId);
        }
        settings.configure(sessionId, command);
        store.updateMetadata(sessionId, command.title(), command.archived());
        if (!command.values().isEmpty() || !command.clear().isEmpty()) {
            store.appendConfig(sessionId, command.values(), command.clear());
        }
        streamer.wakeup(sessionId);
        return SubmissionAck.applied(commandId);
    }

    private boolean isBusy(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        return status != null && (status.isRunning() || status.isParked());
    }

    private Message validateMessage(Message command) {
        if (!StringUtils.hasText(command.text()) && command.fileIds().isEmpty()) {
            throw new SessionRuntimeException("INVALID_INPUT", "text 和 file_ids 不能同时为空");
        }
        List<String> files = fileValidator == null ? command.fileIds() : fileValidator.apply(command.fileIds());
        return command.withFileIds(files);
    }

    private static ToolCallDecisions toDecisions(ToolConfirmationQuestion question, List<ToolDecision> requested) {
        Map<String, ToolDecision> byKey = new LinkedHashMap<>();
        for (ToolDecision decision : requested) {
            if (byKey.put(decision.toolCallId(), decision) != null) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "重复的工具决定: " + decision.toolCallId());
            }
        }
        Set<String> known = new HashSet<>();
        List<ToolCallDecision> decisions = new ArrayList<>();
        for (ToolConfirmationQuestion.ToolCall call : question.toolCalls()) {
            if (!known.add(call.key())) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "重复的问题工具 key: " + call.key());
            }
            if (!call.awaitingDecision()) {
                decisions.add(ToolCallDecision.allow(call.key()));
                continue;
            }
            ToolDecision decision = byKey.get(call.key());
            if (decision == null) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "缺少工具调用的决定: " + call.key());
            }
            decisions.add(decision.approved() ? ToolCallDecision.allow(call.key())
                : ToolCallDecision.deny(call.key(), decision.message()));
        }
        for (String key : byKey.keySet()) {
            if (!known.contains(key)) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "未知的工具调用: " + key);
            }
        }
        return new ToolCallDecisions(decisions);
    }
}
