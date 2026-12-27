package cn.procsl.ping.boot.ai.session;

import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Component
public class SessionEventInboxStore implements InboxStore {

    private static final EventType INBOX_EVENT_TYPE = EventType.of("PING.AI.INBOX");

    private final org.springframework.ai.session.SessionService sessions;
    private final InboxItemCodec codec;
    private final Map<String, List<InboxItem>> cache = new ConcurrentHashMap<>();

    public SessionEventInboxStore(org.springframework.ai.session.SessionService sessions,
                                  InboxItemCodec codec) {
        this.sessions = sessions;
        this.codec = codec;
    }

    @Override
    public List<InboxItem> load(String sessionId) {
        List<InboxItem> cached = cache.get(sessionId);
        if (cached != null) {
            return cached;
        }
        List<InboxItem> loaded = new ArrayList<>();
        List<SessionEvent> events = sessions.getEvents(sessionId,
            EventFilter.builder().eventTypes(Set.of(INBOX_EVENT_TYPE)).lastN(1).build());
        for (SessionEvent event : events) {
            if (event.getPayload() != null
                    && event.getPayload().get("items") instanceof List<?> rawList) {
                for (Object entry : rawList) {
                    if (entry instanceof Map<?, ?> map) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                        loaded.add(codec.fromMap(copy));
                    }
                }
            }
        }
        List<InboxItem> immutable = List.copyOf(loaded);
        cache.put(sessionId, immutable);
        return immutable;
    }

    @Override
    public void save(String sessionId, List<InboxItem> items) {
        List<InboxItem> snapshot = List.copyOf(items);
        cache.put(sessionId, snapshot);
        try {
            List<Map<String, Object>> encoded = new ArrayList<>(snapshot.size());
            for (InboxItem item : snapshot) {
                encoded.add(codec.toMap(item));
            }
            sessions.appendEvent(SessionEvent.builder()
                .sessionId(sessionId)
                .type(INBOX_EVENT_TYPE)
                .payload(Map.of("items", encoded))
                .build());
        } catch (RuntimeException error) {
            org.slf4j.LoggerFactory.getLogger(SessionEventInboxStore.class)
                .warn("保存会话收件箱快照失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    @Override
    public void cacheOnly(String sessionId, List<InboxItem> items) {
        cache.put(sessionId, List.copyOf(items));
    }

    @Override
    public void clear(String sessionId) {
        cache.remove(sessionId);
    }
}
