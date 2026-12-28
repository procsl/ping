package cn.procsl.ping.boot.ai.v2.internal.query;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.v2.internal.context.SessionContexts;
import cn.procsl.ping.boot.ai.v2.internal.inbox.InboxQueue;
import cn.procsl.ping.boot.ai.v2.internal.runtime.SessionCoordinator;
import cn.procsl.ping.boot.ai.v2.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.v2.output.Cursor;
import cn.procsl.ping.boot.ai.v2.output.HistoryPage;
import cn.procsl.ping.boot.ai.v2.output.PendingApproval;
import cn.procsl.ping.boot.ai.v2.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.v2.output.SessionState;
import cn.procsl.ping.boot.ai.v2.output.StreamEvent;
import cn.procsl.ping.boot.ai.v2.output.TimelineEvent;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

public final class SessionQueries {

    private final SessionStore store;
    private final InboxQueue inbox;
    private final SessionContexts contexts;
    private final TurnService turns;
    private final SessionCoordinator coordinator;

    public SessionQueries(SessionStore store, InboxQueue inbox, SessionContexts contexts,
                          TurnService turns, SessionCoordinator coordinator) {
        this.store = store;
        this.inbox = inbox;
        this.contexts = contexts;
        this.turns = turns;
        this.coordinator = coordinator;
    }

    public SessionSnapshot snapshot(String sessionId) {
        Session session = store.require(sessionId);
        TurnStatus status = turns.status(sessionId);
        SessionContexts.ConfigInfo configInfo = contexts.configSummary(sessionId);

        PendingApproval pending = null;
        if (status.isParked()) {
            SessionEvent questionEvent = turns.pendingQuestion(sessionId);
            if (questionEvent != null) {
                pending = contexts.toPending(questionEvent.getId(), ToolConfirmationQuestion.from(questionEvent));
            }
        }

        String stateType = status.isParked() ? SessionState.PARKED
            : status.isRunning() ? SessionState.RUNNING : SessionState.IDLE;
        StopReason stopReason = status.stopReason();
        SessionState state = SessionState.builder(stateType)
            .put(SessionState.STOP_REASON, stopReason == null ? null : stopReason.name())
            .put(SessionState.RUN_ID, status.runId())
            .put(SessionState.TURN_EVENT_ID, status.eventId())
            .put(SessionState.PENDING_APPROVAL, pending)
            .put(SessionState.QUEUE, new SessionState.QueueSnapshot(inbox.snapshot(sessionId)))
            .put(SessionState.QUEUE_PAUSED, coordinator.isQueuePaused(sessionId))
            .put(SessionState.LAST_ERROR, stopReason == StopReason.ERROR ? lastError(sessionId) : null)
            .build();

        Map<String, Object> metadata = session.metadata() == null ? Map.of() : session.metadata();
        String title = metadata.get(SessionMetadata.TITLE) == null
            ? SessionMetadata.DEFAULT_TITLE : String.valueOf(metadata.get(SessionMetadata.TITLE));
        SessionSnapshot.Config config = new SessionSnapshot.Config(configInfo.agentId(), configInfo.modelId(),
            configInfo.modelName(), configInfo.reasoningEffort(), configInfo.workspaceId(), configInfo.toolConfirmations());
        return new SessionSnapshot(session.id(),
            new SessionSnapshot.Metadata(title, Boolean.TRUE.equals(metadata.get(SessionMetadata.ARCHIVED)),
                session.createdAt(), session.expiresAt()),
            config, state);
    }

    public HistoryPage history(String sessionId, Cursor cursor, int limit) {
        store.require(sessionId);
        if (limit <= 0) throw new IllegalArgumentException("limit 必须大于 0");
        Cursor pageCursor = cursor == null ? Cursor.forward(null) : cursor;
        Long position = parsePosition(pageCursor.position());
        List<SessionEvent> raw = store.events(sessionId);
        List<TimelineEvent<?>> selected = new ArrayList<>();

        if (pageCursor.forward()) {
            for (int i = 0; i < raw.size() && selected.size() <= limit; i++) {
                if (position != null && i <= position) continue;
                TimelineEvent<?> view = TimelineProjector.toView(raw.get(i), String.valueOf(i), contexts);
                if (view != null) selected.add(view);
            }
            boolean hasMore = selected.size() > limit;
            if (hasMore) selected = selected.subList(0, limit);
            return page(List.copyOf(selected), hasMore);
        }

        for (int i = raw.size() - 1; i >= 0 && selected.size() <= limit; i--) {
            if (position != null && i >= position) continue;
            TimelineEvent<?> view = TimelineProjector.toView(raw.get(i), String.valueOf(i), contexts);
            if (view != null) selected.add(view);
        }
        boolean hasMore = selected.size() > limit;
        List<TimelineEvent<?>> ascending = new ArrayList<>(hasMore ? selected.subList(0, limit) : selected);
        Collections.reverse(ascending);
        return page(List.copyOf(ascending), hasMore);
    }

    private StreamEvent.ErrorData lastError(String sessionId) {
        List<SessionEvent> errors = store.latestOfType(sessionId, SessionStore.ERROR_TYPE, 1);
        if (errors.isEmpty()) return new StreamEvent.ErrorData("TURN_ERROR", "回合异常结束");
        Map<String, Object> payload = errors.get(0).getPayload();
        Object code = payload.get("code");
        Object message = payload.get("message");
        return new StreamEvent.ErrorData(code == null ? "TURN_ERROR" : code.toString(),
            message == null ? "" : message.toString());
    }

    private static HistoryPage page(List<TimelineEvent<?>> items, boolean hasMore) {
        return new HistoryPage(items, items.isEmpty() ? null : items.get(0).cursor(),
            items.isEmpty() ? null : items.get(items.size() - 1).cursor(), hasMore);
    }

    private static Long parsePosition(String value) {
        if (value == null || value.isBlank()) return null;
        try {
            return Long.parseLong(value);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("无效的 history 游标位置: " + value, error);
        }
    }
}
