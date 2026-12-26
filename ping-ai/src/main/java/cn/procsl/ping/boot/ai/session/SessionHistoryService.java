package cn.procsl.ping.boot.ai.session;

import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class SessionHistoryService {

    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");
    private static final EventType USAGE_EVENT_TYPE = EventType.of("PING.AI.USAGE");
    private static final String PROMPT_TOKENS = "prompt_tokens";
    private static final String COMPLETION_TOKENS = "completion_tokens";
    private static final String TOTAL_TOKENS = "total_tokens";

    private final SessionLifecycleService sessionService;

    public SessionHistoryService(SessionLifecycleService sessionService) {
        this.sessionService = sessionService;
    }

    public List<HistoryItem> findHistory(String sessionId) {
        sessionService.requireSession(sessionId);
        return sessionService.timelineEvents(sessionId).stream()
            .map(SessionHistoryService::toHistoryItem)
            .toList();
    }

    private static HistoryItem toHistoryItem(SessionEvent event) {
        if (USAGE_EVENT_TYPE.equals(event.getType())) {
            var payload = event.getPayload();
            return new HistoryItem(event.getId(), null, null, null,
                new Usage(tokenValue(payload.get(PROMPT_TOKENS)),
                    tokenValue(payload.get(COMPLETION_TOKENS)),
                    tokenValue(payload.get(TOTAL_TOKENS))),
                event.getTimestamp());
        }
        if (ERROR_EVENT_TYPE.equals(event.getType())) {
            var payload = event.getPayload();
            return new HistoryItem(event.getId(), null,
                payload.get("code") == null ? null : payload.get("code").toString(),
                payload.get("message") == null ? null : payload.get("message").toString(),
                null, event.getTimestamp());
        }
        return new HistoryItem(event.getId(), event.getMessage(), null, null, null,
            event.getTimestamp());
    }

    private static Integer tokenValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value.toString());
        } catch (NumberFormatException error) {
            return null;
        }
    }
}
