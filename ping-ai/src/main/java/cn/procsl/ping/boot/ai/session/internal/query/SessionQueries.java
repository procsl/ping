package cn.procsl.ping.boot.ai.session.internal.query;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.session.internal.context.SessionSettings;
import cn.procsl.ping.boot.ai.session.internal.inbox.InboxAdvisor;
import cn.procsl.ping.boot.ai.session.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.session.output.Cursor;
import cn.procsl.ping.boot.ai.session.output.HistoryPage;
import cn.procsl.ping.boot.ai.session.output.PendingApproval;
import cn.procsl.ping.boot.ai.session.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.session.output.SessionState;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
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
    private final InboxAdvisor inbox;
    private final SessionSettings settings;
    private final TurnService turns;

    public SessionQueries(SessionStore store, InboxAdvisor inbox, SessionSettings settings,
                          TurnService turns) {
        this.store = store;
        this.inbox = inbox;
        this.settings = settings;
        this.turns = turns;
    }

    public SessionSnapshot snapshot(String sessionId) {
        Session session = store.require(sessionId);
        TurnStatus status = turns.status(sessionId);
        SessionSettings.ConfigInfo configInfo = settings.configSummary(sessionId);

        PendingApproval pending = null;
        if (status.isParked()) {
            SessionEvent questionEvent = turns.pendingQuestion(sessionId);
            if (questionEvent != null) {
                pending = PendingApproval.from(questionEvent.getId(), ToolConfirmationQuestion.from(questionEvent));
            }
        }

        String stateType = status.isParked() ? SessionState.PARKED
            : status.isRunning() ? SessionState.RUNNING : SessionState.IDLE;
        StopReason stopReason = status.stopReason();
        InboxAdvisor.QueueView queue = inbox.queueView(sessionId);
        SessionState state = SessionState.builder(stateType)
            .put(SessionState.STOP_REASON, stopReason == null ? null : stopReason.name())
            .put(SessionState.RUN_ID, status.runId())
            .put(SessionState.TURN_EVENT_ID, status.eventId())
            .put(SessionState.PENDING_APPROVAL, pending)
            .put(SessionState.QUEUE, new SessionState.QueueSnapshot(queue.items()))
            .put(SessionState.QUEUE_PAUSED, queue.paused())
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
        List<TimelineEvent<?>> selected = new ArrayList<>();
        int batchSize = Math.max(limit * 2, 50);

        if (pageCursor.forward()) {
            long nextAfter = position == null ? 0L : position;
            while (selected.size() <= limit) {
                List<SessionStore.CursorEvent> batch = store.eventsAfter(sessionId, nextAfter, batchSize);
                if (batch.isEmpty()) break;
                for (SessionStore.CursorEvent item : batch) {
                    nextAfter = item.cursor();
                    TimelineEvent<?> view = historyView(item);
                    if (view != null) selected.add(view);
                    if (selected.size() > limit) break;
                }
                if (batch.size() < batchSize) break;
            }
            boolean hasMore = selected.size() > limit;
            if (hasMore) selected = selected.subList(0, limit);
            return page(List.copyOf(selected), hasMore);
        }

        Long before = position;
        while (selected.size() <= limit) {
            List<SessionStore.CursorEvent> batch = store.eventsBefore(sessionId, before, batchSize);
            if (batch.isEmpty()) break;
            for (int i = batch.size() - 1; i >= 0 && selected.size() <= limit; i--) {
                SessionStore.CursorEvent item = batch.get(i);
                before = item.cursor();
                TimelineEvent<?> view = historyView(item);
                if (view != null) selected.add(view);
            }
            if (batch.size() < batchSize) break;
        }
        boolean hasMore = selected.size() > limit;
        List<TimelineEvent<?>> ascending = new ArrayList<>(hasMore ? selected.subList(0, limit) : selected);
        Collections.reverse(ascending);
        return page(List.copyOf(ascending), hasMore);
    }

    private static TimelineEvent<?> historyView(SessionStore.CursorEvent item) {
        TimelineEvent<?> view = TimelineProjector.toView(item.event(), String.valueOf(item.cursor()));
        return view != null && TimelineEvent.QUEUE_CHANGED.equals(view.type()) ? null : view;
    }

    private TimelineEvent.ErrorBody lastError(String sessionId) {
        List<SessionEvent> errors = store.latestOfType(sessionId, SessionStore.ERROR_TYPE, 1);
        if (errors.isEmpty()) return new TimelineEvent.ErrorBody("TURN_ERROR", "回合异常结束");
        Map<String, Object> payload = errors.get(0).getPayload();
        Object code = payload.get("code");
        Object message = payload.get("message");
        return new TimelineEvent.ErrorBody(code == null ? "TURN_ERROR" : code.toString(),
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
