package cn.procsl.ping.boot.ai.v2.internal.inbox;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.v2.input.MessageInput;
import cn.procsl.ping.boot.ai.v2.output.SessionState;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class InboxQueue {

    public static final EventType EVENT_TYPE = EventType.of("AI.V2.INBOX");

    private static final String STATUS_QUEUED = "QUEUED";
    private static final String STATUS_DISPATCHING = "DISPATCHING";
    private static final String STATUS_FAILED = "FAILED";

    private final SessionService sessions;

    public InboxQueue(SessionService sessions) {
        this.sessions = sessions;
    }

    public List<Entry> list(String sessionId) {
        List<SessionEvent> events = sessions.getEvents(sessionId,
            org.springframework.ai.session.EventFilter.builder().eventTypes(Set.of(EVENT_TYPE)).lastN(1).build());
        if (events.isEmpty()) {
            return List.of();
        }
        return fromPayload(events.get(events.size() - 1).getPayload());
    }

    public List<SessionState.QueueItem> snapshot(String sessionId) {
        return list(sessionId).stream().map(Entry::toView).toList();
    }

    public int pendingCount(String sessionId) {
        return list(sessionId).size();
    }

    public Entry enqueue(String sessionId, String inputId, MessageInput input) {
        List<Entry> current = new ArrayList<>(list(sessionId));
        Entry entry = new Entry(UUID.randomUUID().toString(), inputId, input.text(), input.fileIds(),
            input.delivery(), STATUS_QUEUED, input.permissionRules());
        current.add(entry);
        save(sessionId, current);
        return entry;
    }

    public Entry claimNext(String sessionId) {
        List<Entry> current = new ArrayList<>(list(sessionId));
        for (int i = 0; i < current.size(); i++) {
            Entry entry = current.get(i);
            if (STATUS_QUEUED.equals(entry.status())) {
                Entry claimed = entry.withStatus(STATUS_DISPATCHING);
                current.set(i, claimed);
                save(sessionId, current);
                return claimed;
            }
        }
        return null;
    }

    public void complete(String sessionId, String itemId) {
        remove(sessionId, itemId);
    }

    public void remove(String sessionId, String itemId) {
        List<Entry> remaining = list(sessionId).stream()
            .filter(entry -> !entry.itemId().equals(itemId)).toList();
        save(sessionId, remaining);
    }

    public void removeSteers(String sessionId, List<String> itemIds) {
        Set<String> ids = Set.copyOf(itemIds);
        List<Entry> remaining = list(sessionId).stream()
            .filter(entry -> !ids.contains(entry.itemId())).toList();
        save(sessionId, remaining);
    }

    public void requeue(String sessionId, List<Entry> entries) {
        if (entries == null || entries.isEmpty()) return;
        Set<String> ids = entries.stream().map(Entry::itemId).collect(java.util.stream.Collectors.toSet());
        List<Entry> current = new ArrayList<>(list(sessionId).stream()
            .filter(entry -> !ids.contains(entry.itemId())).toList());
        List<Entry> restored = entries.stream().map(entry -> entry.withStatus(STATUS_QUEUED)).toList();
        current.addAll(0, restored);
        save(sessionId, current);
    }

    public List<Entry> peekSteers(String sessionId) {
        return list(sessionId).stream()
            .filter(entry -> MessageInput.STEER.equals(entry.delivery()) && STATUS_QUEUED.equals(entry.status()))
            .toList();
    }

    public void fail(String sessionId, String itemId) {
        List<Entry> current = new ArrayList<>(list(sessionId));
        for (int i = 0; i < current.size(); i++) {
            if (current.get(i).itemId().equals(itemId)) {
                current.set(i, current.get(i).withStatus(STATUS_FAILED));
            }
        }
        save(sessionId, current);
    }

    public boolean hasQueued(String sessionId) {
        return list(sessionId).stream().anyMatch(entry -> STATUS_QUEUED.equals(entry.status()));
    }

    private void save(String sessionId, List<Entry> entries) {
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(EVENT_TYPE)
            .payload("items", entries.stream().map(Entry::toMap).toList()).build());
    }

    private static List<Entry> fromPayload(Map<String, Object> payload) {
        if (!(payload.get("items") instanceof List<?> list)) {
            return List.of();
        }
        List<Entry> result = new ArrayList<>();
        for (Object element : list) {
            if (!(element instanceof Map<?, ?> map)) continue;
            List<String> files = map.get("fileIds") instanceof List<?> ids
                ? ids.stream().map(String::valueOf).toList() : List.of();
            List<PermissionRule> rules = new ArrayList<>();
            if (map.get("permissionRules") instanceof List<?> ruleList) {
                for (Object rule : ruleList) {
                    if (rule instanceof Map<?, ?> ruleMap) rules.add(PermissionRule.fromMap(ruleMap));
                }
            }
            result.add(new Entry(String.valueOf(map.get("itemId")), String.valueOf(map.get("inputId")),
                map.get("text") == null ? "" : String.valueOf(map.get("text")), files,
                String.valueOf(map.get("delivery")), String.valueOf(map.get("status")), rules));
        }
        return result;
    }

    public record Entry(String itemId, String inputId, String text, List<String> fileIds,
                        String delivery, String status, List<PermissionRule> permissionRules) {
        public Entry {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            permissionRules = permissionRules == null ? List.of() : List.copyOf(permissionRules);
        }

        Entry withStatus(String value) {
            return new Entry(itemId, inputId, text, fileIds, delivery, value, permissionRules);
        }

        public MessageInput toInput() {
            return new MessageInput(text, fileIds, delivery, inputId, permissionRules);
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("itemId", itemId);
            map.put("inputId", inputId);
            map.put("text", text == null ? "" : text);
            map.put("fileIds", fileIds);
            map.put("delivery", delivery);
            map.put("status", status);
            map.put("permissionRules", permissionRules.stream().map(PermissionRule::toMap).toList());
            return map;
        }

        SessionState.QueueItem toView() {
            return new SessionState.QueueItem(itemId, text, delivery, status, fileIds);
        }
    }
}
