package cn.procsl.ping.boot.ai.v2.internal.inbox;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.v2.SessionRuntimeException;
import cn.procsl.ping.boot.ai.v2.command.Delivery;
import cn.procsl.ping.boot.ai.v2.command.Message;
import cn.procsl.ping.boot.ai.v2.output.SessionState;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionContexts;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;

public final class InboxAdvisor implements StreamAdvisor {

    public static final EventType EVENT_TYPE = EventType.of("AI.V2.INBOX");

    private static final int MAX_ATTEMPTS = 10;
    private static final EventFilter LATEST_STATE = EventFilter.builder()
        .eventTypes(Set.of(EVENT_TYPE)).lastN(1).build();

    private final SessionService sessions;
    private final TurnService turns;
    private final Consumer<Queued> onDispatch;

    public InboxAdvisor(SessionService sessions, TurnService turns, Consumer<Queued> onDispatch) {
        this.sessions = sessions;
        this.turns = turns;
        this.onDispatch = onDispatch;
    }

    @Override
    public String getName() {
        return "InboxAdvisor";
    }

    @Override
    public int getOrder() {
        return TurnStatusAdvisor.DEFAULT_ORDER - 100;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        String sessionId = SessionContexts.sessionId(request.context());
        return chain.nextStream(request)
            .doOnComplete(() -> dispatchNext(sessionId))
            .doOnError(error -> dispatchNext(sessionId));
    }

    private void dispatchNext(String sessionId) {
        if (isPaused(sessionId)) return;
        TurnStatus status = turns.status(sessionId);
        if (status.isRunning() || status.isParked()) return;
        Entry next = takeNext(sessionId);
        if (next == null) return;
        try {
            onDispatch.accept(new Queued(sessionId, next, next.toCommand()));
        } catch (RuntimeException error) {
            prepend(sessionId, List.of(next));
        }
    }

    public Admission admit(String sessionId, Message command, boolean busy) {
        if (!busy) {
            return Admission.pass();
        }
        if (command.delivery() == Delivery.IMMEDIATE) {
            throw new SessionRuntimeException("SESSION_BUSY", "会话正在运行或等待审批: " + sessionId);
        }
        Delivery queued = command.delivery() == Delivery.STEER ? Delivery.STEER : Delivery.QUEUE;
        Entry entry = enqueue(sessionId, command.commandId(), command.withDelivery(queued));
        return Admission.queued(entry);
    }

    public List<Entry> list(String sessionId) {
        return state(sessions.getEvents(sessionId, LATEST_STATE)).items();
    }

    public List<SessionState.QueueItem> snapshot(String sessionId) {
        return list(sessionId).stream().map(Entry::toView).toList();
    }

    public boolean isPaused(String sessionId) {
        return state(sessions.getEvents(sessionId, LATEST_STATE)).paused();
    }

    public void setPaused(String sessionId, boolean paused) {
        mutate(sessionId, current -> current.paused() == paused
            ? current : new QueueState(current.items(), paused));
    }

    public boolean hasQueued(String sessionId) {
        return !list(sessionId).isEmpty();
    }

    public Entry enqueue(String sessionId, String commandId, Message command) {
        Entry entry = new Entry(UUID.randomUUID().toString(), commandId, command.text(), command.fileIds(),
            command.delivery(), command.permissionRules());
        mutate(sessionId, current -> {
            List<Entry> items = new ArrayList<>(current.items());
            items.add(entry);
            return new QueueState(items, current.paused());
        });
        return entry;
    }

    public Entry takeNext(String sessionId) {
        List<Entry> head = new ArrayList<>();
        mutate(sessionId, current -> {
            head.clear();
            if (current.items().isEmpty()) return current;
            Entry next = current.items().get(0);
            head.add(next);
            return new QueueState(current.items().subList(1, current.items().size()), current.paused());
        });
        return head.isEmpty() ? null : head.get(0);
    }

    public void remove(String sessionId, String itemId) {
        removeAll(sessionId, List.of(itemId));
    }

    public void removeAll(String sessionId, List<String> itemIds) {
        if (itemIds == null || itemIds.isEmpty()) return;
        Set<String> ids = Set.copyOf(itemIds);
        mutate(sessionId, current -> {
            List<Entry> remaining = current.items().stream()
                .filter(entry -> !ids.contains(entry.itemId())).toList();
            return remaining.size() == current.items().size()
                ? current : new QueueState(remaining, current.paused());
        });
    }

    public void prepend(String sessionId, List<Entry> entries) {
        if (entries == null || entries.isEmpty()) return;
        Set<String> ids = entries.stream().map(Entry::itemId).collect(Collectors.toSet());
        mutate(sessionId, current -> {
            List<Entry> merged = new ArrayList<>(entries);
            current.items().stream().filter(entry -> !ids.contains(entry.itemId())).forEach(merged::add);
            return new QueueState(merged, current.paused());
        });
    }

    public List<Entry> peekSteers(String sessionId) {
        return list(sessionId).stream().filter(entry -> entry.delivery() == Delivery.STEER).toList();
    }

    private QueueState mutate(String sessionId, Function<QueueState, QueueState> change) {
        for (int attempt = 0; attempt < MAX_ATTEMPTS; attempt++) {
            long version = sessions.getEventVersion(sessionId);
            QueueState current = state(sessions.getEvents(sessionId, LATEST_STATE));
            QueueState next = change.apply(current);
            if (next.equals(current)) return current;
            SessionEvent event = SessionEvent.builder().sessionId(sessionId).type(EVENT_TYPE)
                .payload("items", next.items().stream().map(Entry::toMap).toList())
                .payload("paused", next.paused())
                .build();
            if (sessions.appendEvents(sessionId, List.of(event), version)) {
                return next;
            }
        }
        throw new IllegalStateException("队列状态并发写入冲突: " + sessionId);
    }

    private static QueueState state(List<SessionEvent> events) {
        if (events.isEmpty()) return new QueueState(List.of(), false);
        return fromPayload(events.get(events.size() - 1).getPayload());
    }

    private static QueueState fromPayload(Map<String, Object> payload) {
        List<Entry> items = new ArrayList<>();
        if (payload.get("items") instanceof List<?> list) {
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
                Object delivery = map.get("delivery");
                items.add(new Entry(String.valueOf(map.get("itemId")), String.valueOf(map.get("commandId")),
                    map.get("text") == null ? "" : String.valueOf(map.get("text")), files,
                    Delivery.parse(delivery == null ? null : String.valueOf(delivery)), rules));
            }
        }
        return new QueueState(items, Boolean.TRUE.equals(payload.get("paused")));
    }

    private record QueueState(List<Entry> items, boolean paused) {
        QueueState {
            items = List.copyOf(items);
        }
    }

    public record Admission(boolean accepted, Entry entry) {
        static Admission pass() {
            return new Admission(true, null);
        }

        static Admission queued(Entry entry) {
            return new Admission(false, entry);
        }

        public boolean enqueued() {
            return !accepted;
        }
    }

    public record Queued(String sessionId, Entry entry, Message message) {
        public String itemId() {
            return entry.itemId();
        }
    }

    public record Entry(String itemId, String commandId, String text, List<String> fileIds,
                        Delivery delivery, List<PermissionRule> permissionRules) {
        public Entry {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            permissionRules = permissionRules == null ? List.of() : List.copyOf(permissionRules);
        }

        public Message toCommand() {
            return new Message(text, fileIds, delivery, commandId, permissionRules);
        }

        Map<String, Object> toMap() {
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("itemId", itemId);
            map.put("commandId", commandId);
            map.put("text", text == null ? "" : text);
            map.put("fileIds", fileIds);
            map.put("delivery", delivery.name());
            map.put("permissionRules", permissionRules.stream().map(PermissionRule::toMap).toList());
            return map;
        }

        SessionState.QueueItem toView() {
            return new SessionState.QueueItem(itemId, text, delivery.name(), "QUEUED", fileIds);
        }
    }
}
