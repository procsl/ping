package cn.procsl.ping.boot.ai.v2.internal.runtime;

import cn.procsl.ping.boot.ai.v2.SessionRuntimeException;
import cn.procsl.ping.boot.ai.v2.input.ApprovalInput;
import cn.procsl.ping.boot.ai.v2.input.CancelInput;
import cn.procsl.ping.boot.ai.v2.input.ConfigureInput;
import cn.procsl.ping.boot.ai.v2.input.MessageInput;
import cn.procsl.ping.boot.ai.v2.input.SessionInput;
import cn.procsl.ping.boot.ai.v2.input.SessionSpec;
import cn.procsl.ping.boot.ai.v2.internal.context.SessionContexts;
import cn.procsl.ping.boot.ai.v2.internal.inbox.InboxQueue;
import cn.procsl.ping.boot.ai.v2.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.v2.internal.turn.TurnExecutor;
import cn.procsl.ping.boot.ai.v2.output.PendingApproval;
import cn.procsl.ping.boot.ai.v2.output.SessionState;
import cn.procsl.ping.boot.ai.v2.output.StreamEvent;
import cn.procsl.ping.boot.ai.v2.output.SubmissionAck;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.session.SessionEvent;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

public final class SessionCoordinator {

    private final SessionStore store;
    private final InboxQueue inbox;
    private final SessionContexts contexts;
    private final TurnService turns;
    private final TurnExecutor executor;
    private final SessionRegistry registry = new SessionRegistry();

    public SessionCoordinator(SessionStore store, InboxQueue inbox, SessionContexts contexts,
                              TurnService turns, TurnExecutor executor) {
        this.store = store;
        this.inbox = inbox;
        this.contexts = contexts;
        this.turns = turns;
        this.executor = executor;
    }

    public String create(SessionSpec spec) {
        SessionSpec value = spec == null ? SessionSpec.of(null) : spec;
        List<SessionEvent> branchEvents = List.of();
        Map<String, Object> inherited = Map.of();
        String title = value.title();

        if (value.origin() != null) {
            store.require(value.origin().sessionId());
            TurnStatus sourceStatus = turns.status(value.origin().sessionId());
            if (sourceStatus.isRunning() || sourceStatus.isParked()) {
                throw new SessionRuntimeException("SESSION_BUSY", "分支来源会话正在运行或等待审批");
            }
            branchEvents = store.branchPrefix(value.origin().sessionId(), value.origin().userMessageIndex());
            inherited = contexts.sessionOverrides(value.origin().sessionId());
            if (title == null || title.isBlank()) title = store.sourceDefaultTitle(value.origin().sessionId());
        }

        Map<String, Object> settings = contexts.specSettings(inherited, value);
        String id = store.create(title, value.archived(), branchEvents);
        contexts.writeInitial(id, settings);
        return id;
    }

    public SubmissionAck submit(String sessionId, SessionInput input) {
        if (input == null) {
            throw new SessionRuntimeException("INVALID_INPUT", "input 不能为空");
        }
        SessionSlot slot = registry.slot(sessionId);
        slot.lock.lock();
        try {
            store.require(sessionId);
            String explicitInputId = inputIdOf(input);
            String commandId = explicitInputId != null && !explicitInputId.isBlank()
                ? explicitInputId : UUID.randomUUID().toString();
            if (explicitInputId != null && !explicitInputId.isBlank()) {
                SubmissionAck previous = slot.handled.get(explicitInputId);
                if (previous != null) return previous;
            }
            SubmissionAck ack = switch (input.type()) {
                case SessionInput.MESSAGE -> submitMessageLocked(sessionId, slot, input.message(), commandId);
                case SessionInput.APPROVAL -> submitApprovalLocked(sessionId, slot, input.approval(), commandId);
                case SessionInput.CANCEL -> submitCancelLocked(sessionId, slot, input.cancel(), commandId);
                case SessionInput.CONFIGURE -> submitConfigureLocked(sessionId, slot, input.configure(), commandId);
                default -> throw new SessionRuntimeException("INVALID_INPUT", "不支持的输入类型: " + input.type());
            };
            slot.remember(commandId, ack);
            return ack;
        } finally {
            slot.lock.unlock();
        }
    }

    public Flux<StreamEvent<?>> stream(String sessionId) {
        store.require(sessionId);
        return registry.slot(sessionId).hub.asFlux();
    }

    public boolean isQueuePaused(String sessionId) {
        SessionSlot slot = registry.slot(sessionId);
        slot.lock.lock();
        boolean paused;
        try {
            paused = slot.queuePaused;
        } finally {
            slot.lock.unlock();
        }
        return paused;
    }

    public void close() {
        registry.closeAll();
    }

    private SubmissionAck submitMessageLocked(String sessionId, SessionSlot slot, MessageInput raw, String commandId) {
        MessageInput input = contexts.validateMessage(raw);
        boolean busy = isBusyLocked(sessionId, slot);
        if (MessageInput.IMMEDIATE.equals(input.delivery()) && busy) {
            throw new SessionRuntimeException("SESSION_BUSY", "会话正在运行或等待审批: " + sessionId);
        }

        if (MessageInput.QUEUE.equals(input.delivery())
                || MessageInput.STEER.equals(input.delivery()) && busy
                || MessageInput.AUTO.equals(input.delivery()) && busy) {
            MessageInput queued = new MessageInput(input.text(), input.fileIds(),
                MessageInput.STEER.equals(input.delivery()) ? MessageInput.STEER : MessageInput.QUEUE,
                input.inputId(), input.permissionRules());
            InboxQueue.Entry item = inbox.enqueue(sessionId, commandId, queued);
            emitQueueChanged(sessionId, StreamEvent.QUEUE_ENQUEUED, item.itemId());
            if (!busy) scheduleDrainLocked(sessionId, slot);
            return SubmissionAck.enqueued(commandId, item.itemId());
        }

        slot.queuePaused = false;
        String turnId = UUID.randomUUID().toString();
        SessionSlot.ActiveRun run = startActiveLocked(slot, turnId);
        Thread.startVirtualThread(() -> {
            executeAndFinish(sessionId, slot, run, TurnExecutor.Work.start(input.text(), input.fileIds(),
                input.permissionRules(), turnId));
            scheduleDrain(sessionId);
        });
        return SubmissionAck.started(commandId, turnId);
    }

    private SubmissionAck submitApprovalLocked(String sessionId, SessionSlot slot, ApprovalInput input, String commandId) {
        TurnStatus status = turns.status(sessionId);
        if (!status.isParked()) {
            throw new SessionRuntimeException("NOT_WAITING_APPROVAL", "会话当前不在等待审批: " + sessionId);
        }
        if (slot.active != null) {
            throw new SessionRuntimeException("AGENT_BUSY", "会话正在执行中: " + sessionId);
        }
        SessionEvent pending = turns.pendingQuestion(sessionId);
        if (pending == null || !input.questionId().equals(pending.getId())) {
            throw new SessionRuntimeException("APPROVAL_EXPIRED", "审批问题不存在或已失效: " + input.questionId());
        }
        ToolConfirmationQuestion question = ToolConfirmationQuestion.from(pending);
        org.springframework.ai.model.tool.ToolCallDecisions decisions =
            contexts.toDecisions(question, input.decisions());
        slot.queuePaused = false;
        String turnId = UUID.randomUUID().toString();
        SessionSlot.ActiveRun run = startActiveLocked(slot, turnId);
        Thread.startVirtualThread(() -> {
            executeAndFinish(sessionId, slot, run, TurnExecutor.Work.resume(decisions, turnId));
            scheduleDrain(sessionId);
        });
        return SubmissionAck.started(commandId, turnId);
    }

    private SubmissionAck submitCancelLocked(String sessionId, SessionSlot slot, CancelInput input, String commandId) {
        String reason = input.reason() == null || input.reason().isBlank() ? "用户取消" : input.reason();
        if (input.targetItemId() != null && !input.targetItemId().isBlank()) {
            inbox.remove(sessionId, input.targetItemId());
            emitQueueChanged(sessionId, StreamEvent.QUEUE_REMOVED, input.targetItemId());
            return SubmissionAck.applied(commandId);
        }

        slot.queuePaused = true;
        TurnStatus status = turns.status(sessionId);
        if (status.isParked()) {
            SessionEvent pending = turns.pendingQuestion(sessionId);
            if (pending != null) turns.resume(sessionId, null, pending.getId(), null);
            turns.stop(sessionId, reason);
            emit(sessionId, new StreamEvent<>(StreamEvent.CANCELLED, sessionId, null, new StreamEvent.ReasonData(reason)));
            emitQueueChanged(sessionId, StreamEvent.QUEUE_PAUSED, null);
            return SubmissionAck.applied(commandId);
        }
        if (status.isRunning() || slot.active != null) {
            turns.stop(sessionId, reason);
            if (slot.active != null) {
                slot.active.cancelled.set(true);
                slot.active.cancellation.tryEmitEmpty();
            }
        }
        emitQueueChanged(sessionId, StreamEvent.QUEUE_PAUSED, null);
        return SubmissionAck.applied(commandId);
    }

    private SubmissionAck submitConfigureLocked(String sessionId, SessionSlot slot, ConfigureInput input, String commandId) {
        if (isBusyLocked(sessionId, slot)) {
            throw new SessionRuntimeException("SESSION_BUSY", "会话忙碌时不允许修改运行配置: " + sessionId);
        }
        contexts.configure(sessionId, input);
        store.updateMetadata(sessionId, input.title(), input.archived());
        if (!input.values().isEmpty() || !input.clear().isEmpty()) {
            store.appendConfig(sessionId, input.values(), input.clear());
        }
        return SubmissionAck.applied(commandId);
    }

    private SessionSlot.ActiveRun startActiveLocked(SessionSlot slot, String turnId) {
        SessionSlot.ActiveRun run = new SessionSlot.ActiveRun(turnId);
        slot.active = run;
        return run;
    }

    private void executeAndFinish(String sessionId, SessionSlot slot, SessionSlot.ActiveRun run, TurnExecutor.Work work) {
        Supplier<List<Message>> steers = () -> admitSteers(sessionId, slot);
        cn.procsl.ping.boot.ai.v2.RuntimeEnvironment context = contexts.environment(sessionId, work.extraRules());
        TurnExecutor.Result result = executor.run(sessionId, work, context, run.cancellation,
            run.cancelled::get, steers, signal -> handleSignal(sessionId, run.turnId, signal));

        run.outcome = result;
        slot.lock.lock();
        try {
            if (Objects.equals(slot.active, run)) slot.active = null;
        } finally {
            slot.lock.unlock();
        }
        emitOutcome(sessionId, run.turnId, result);
    }

    private void drainLoop(String sessionId) {
        while (true) {
            SessionSlot slot = registry.slot(sessionId);
            InboxQueue.Entry item;
            SessionSlot.ActiveRun run;
            slot.lock.lock();
            try {
                if (slot.queuePaused || slot.active != null || isTurnBusy(sessionId)) {
                    slot.drainScheduled = false;
                    return;
                }
                item = inbox.claimNext(sessionId);
                if (item == null) {
                    slot.drainScheduled = false;
                    return;
                }
                run = new SessionSlot.ActiveRun(UUID.randomUUID().toString());
                slot.active = run;
            } finally {
                slot.lock.unlock();
            }

            emitQueueChanged(sessionId, StreamEvent.QUEUE_DISPATCHED, item.itemId());
            TurnExecutor.Work work = TurnExecutor.Work.start(item.text(), item.fileIds(),
                item.permissionRules(), run.turnId);
            executeAndFinish(sessionId, slot, run, work);
            TurnExecutor.Result result = run.outcome;

            slot.lock.lock();
            try {
                TurnStatus after = turns.status(sessionId);
                if (result != null && result.ok() || after.isParked()) {
                    inbox.complete(sessionId, item.itemId());
                    emitQueueChanged(sessionId, StreamEvent.QUEUE_COMPLETED, item.itemId());
                } else if (result != null && TurnExecutor.Result.CANCELLED.equals(result.outcome())) {
                    inbox.requeue(sessionId, List.of(item));
                    emitQueueChanged(sessionId, StreamEvent.QUEUE_PAUSED, item.itemId());
                } else {
                    inbox.fail(sessionId, item.itemId());
                    emitQueueChanged(sessionId, StreamEvent.QUEUE_FAILED, item.itemId());
                }
                if (after.isParked() || slot.queuePaused || result != null
                        && TurnExecutor.Result.CANCELLED.equals(result.outcome())) {
                    slot.drainScheduled = false;
                    return;
                }
            } finally {
                slot.lock.unlock();
            }
        }
    }

    private void scheduleDrain(String sessionId) {
        SessionSlot slot = registry.slot(sessionId);
        slot.lock.lock();
        try {
            scheduleDrainLocked(sessionId, slot);
        } finally {
            slot.lock.unlock();
        }
    }

    private void scheduleDrainLocked(String sessionId, SessionSlot slot) {
        if (slot.queuePaused || slot.active != null || slot.drainScheduled || !inbox.hasQueued(sessionId)) {
            return;
        }
        slot.drainScheduled = true;
        Thread.startVirtualThread(() -> drainLoop(sessionId));
    }

    private List<Message> admitSteers(String sessionId, SessionSlot slot) {
        slot.lock.lock();
        try {
            List<InboxQueue.Entry> steers = inbox.peekSteers(sessionId);
            if (steers.isEmpty()) return List.of();
            List<InboxQueue.Entry> appended = new ArrayList<>();
            for (InboxQueue.Entry entry : steers) {
                try {
                    store.appendSteerMessage(sessionId, entry.text(), entry.fileIds());
                    appended.add(entry);
                } catch (RuntimeException error) {
                    break;
                }
            }
            List<String> appendedIds = appended.stream().map(InboxQueue.Entry::itemId).toList();
            inbox.removeSteers(sessionId, appendedIds);
            List<InboxQueue.Entry> failed = steers.stream()
                .filter(entry -> !appendedIds.contains(entry.itemId())).toList();
            if (!failed.isEmpty()) inbox.requeue(sessionId, failed);
            emitQueueChanged(sessionId, StreamEvent.QUEUE_STEERED, null);
            return appended.stream().map(entry -> (Message) toUserMessage(entry)).toList();
        } finally {
            slot.lock.unlock();
        }
    }

    private org.springframework.ai.chat.messages.UserMessage toUserMessage(InboxQueue.Entry entry) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (!entry.fileIds().isEmpty()) {
            metadata.put(cn.procsl.ping.boot.ai.media.MediaFileService.FILE_IDS_METADATA, entry.fileIds());
        }
        return org.springframework.ai.chat.messages.UserMessage.builder()
            .text(entry.text()).metadata(metadata).build();
    }

    private void handleSignal(String sessionId, String turnId, TurnExecutor.Signal signal) {
        switch (signal.type()) {
            case TurnExecutor.Signal.TEXT -> {
                var body = (TurnExecutor.Signal.Text) signal.body();
                emit(sessionId, new StreamEvent<>(StreamEvent.TEXT_DELTA, sessionId, turnId,
                    new StreamEvent.TextDelta(body.text())));
            }
            case TurnExecutor.Signal.REASONING -> {
                var body = (TurnExecutor.Signal.Text) signal.body();
                emit(sessionId, new StreamEvent<>(StreamEvent.REASONING_DELTA, sessionId, turnId,
                    new StreamEvent.ReasoningDelta(body.text())));
            }
            case TurnExecutor.Signal.TOOL_CALL -> {
                var body = (TurnExecutor.Signal.ToolCallData) signal.body();
                emit(sessionId, new StreamEvent<>(StreamEvent.TOOL_CALL, sessionId, turnId,
                    new StreamEvent.ToolCallData(body.id(), body.name(), body.arguments())));
            }
            case TurnExecutor.Signal.TOOL_RESULT -> {
                var body = (TurnExecutor.Signal.ToolResultData) signal.body();
                emit(sessionId, new StreamEvent<>(StreamEvent.TOOL_RESULT, sessionId, turnId,
                    new StreamEvent.ToolResultData(body.id(), body.name(), body.output(), body.error())));
            }
            case TurnExecutor.Signal.USAGE -> {
                var body = (TurnExecutor.Signal.UsageData) signal.body();
                Map<String, Object> payload = new LinkedHashMap<>();
                if (body.prompt() != null) payload.put("prompt_tokens", body.prompt());
                if (body.completion() != null) payload.put("completion_tokens", body.completion());
                payload.put("total_tokens", body.total());
                store.appendUsage(sessionId, payload);
                emit(sessionId, new StreamEvent<>(StreamEvent.USAGE, sessionId, turnId,
                    new StreamEvent.UsageData(body.prompt(), body.completion(), body.total())));
            }
            default -> { }
        }
    }

    private void emitOutcome(String sessionId, String turnId, TurnExecutor.Result result) {
        if (result == null) return;
        switch (result.outcome()) {
            case TurnExecutor.Result.FAILED -> {
                store.appendError(sessionId, result.errorCode(), result.errorMessage());
                emit(sessionId, new StreamEvent<>(StreamEvent.ERROR, sessionId, turnId,
                    new StreamEvent.ErrorData(result.errorCode(), result.errorMessage())));
            }
            case TurnExecutor.Result.CANCELLED -> emit(sessionId, new StreamEvent<>(StreamEvent.CANCELLED,
                sessionId, turnId, new StreamEvent.ReasonData(
                    result.errorMessage() == null ? "已取消" : result.errorMessage())));
            default -> emit(sessionId, settlementEvent(sessionId, turnId, result.finishReason()));
        }
    }

    private StreamEvent<?> settlementEvent(String sessionId, String turnId, String finishReason) {
        TurnStatus status = turns.status(sessionId);
        if (status.isParked()) {
            SessionEvent pending = turns.pendingQuestion(sessionId);
            if (pending == null) {
                return new StreamEvent<>(StreamEvent.ERROR, sessionId, turnId,
                    new StreamEvent.ErrorData("APPROVAL_MISSING", "缺少待审批问题"));
            }
            PendingApproval view = contexts.toPending(pending.getId(), ToolConfirmationQuestion.from(pending));
            return new StreamEvent<>(StreamEvent.APPROVAL_REQUIRED, sessionId, turnId,
                new StreamEvent.ApprovalData(view.questionId(), view.calls()));
        }
        StopReason reason = status.stopReason();
        if (reason == StopReason.STOPPED || reason == StopReason.CANCELLED) {
            return new StreamEvent<>(StreamEvent.CANCELLED, sessionId, turnId, new StreamEvent.ReasonData(reason.name()));
        }
        if (reason == StopReason.ERROR) {
            return new StreamEvent<>(StreamEvent.ERROR, sessionId, turnId,
                new StreamEvent.ErrorData("TURN_ERROR", "回合异常结束"));
        }
        return new StreamEvent<>(StreamEvent.DONE, sessionId, turnId, new StreamEvent.DoneData(finishReason));
    }

    private void emitQueueChanged(String sessionId, String reason, String itemId) {
        List<SessionState.QueueItem> items = inbox.snapshot(sessionId);
        emit(sessionId, new StreamEvent<>(StreamEvent.QUEUE_CHANGED, sessionId, null,
            new StreamEvent.QueueData(reason, itemId, items)));
    }

    private void emit(String sessionId, StreamEvent<?> event) {
        registry.slot(sessionId).publish(event);
    }

    private boolean isBusyLocked(String sessionId, SessionSlot slot) {
        return slot.active != null || isTurnBusy(sessionId);
    }

    private boolean isTurnBusy(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        return status != null && (status.isRunning() || status.isParked());
    }

    private static String inputIdOf(SessionInput input) {
        return switch (input.type()) {
            case SessionInput.MESSAGE -> input.message().inputId();
            case SessionInput.APPROVAL -> input.approval().inputId();
            case SessionInput.CANCEL -> input.cancel().inputId();
            case SessionInput.CONFIGURE -> input.configure().inputId();
            default -> null;
        };
    }
}
