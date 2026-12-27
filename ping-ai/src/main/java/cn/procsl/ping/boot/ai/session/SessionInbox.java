package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.session.SessionManager.QueueChange;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

class SessionInbox {

    static final String DELIVERY_QUEUE = "queue";
    static final String DELIVERY_STEER = "steer";
    static final String STATUS_QUEUED = "queued";
    static final String STATUS_DISPATCHING = "dispatching";
    static final String STATUS_FAILED = "failed";

    private static final Logger log = LoggerFactory.getLogger(SessionInbox.class);
    private static final EventType INBOX_EVENT_TYPE = EventType.of("PING.AI.INBOX");
    private static final int MAX_INBOX_ITEMS = 50;
    private static final int MAX_MODEL_FILES_PER_MESSAGE = 40;

    private final SessionService sessions;
    private final MediaFileService mediaFiles;
    private final Map<String, List<Item>> cache = new ConcurrentHashMap<>();
    private final Map<String, Object> locks = new ConcurrentHashMap<>();
    private final Set<String> paused = ConcurrentHashMap.newKeySet();

    SessionInbox(SessionService sessions, MediaFileService mediaFiles) {
        this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
        this.mediaFiles = Objects.requireNonNull(mediaFiles, "mediaFiles 不能为空");
    }

    List<Item> list(String sessionId) {
        synchronized (lock(sessionId)) {
            return load(sessionId);
        }
    }

    boolean isPaused(String sessionId) {
        return paused.contains(sessionId);
    }

    List<Item> enqueue(String sessionId, String text, List<String> fileIds, List<String> modelFileIds,
                       String delivery, boolean first, boolean busy) {
        List<String> attachments = safeList(mediaFiles.validateForModel(fileIds));
        List<String> modelAttachments = modelFileIds == null ? List.of()
            : safeList(mediaFiles.validateForModel(modelFileIds, MAX_MODEL_FILES_PER_MESSAGE));
        if (!StringUtils.hasText(text) && attachments.isEmpty() && modelAttachments.isEmpty()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "提示词和附件不能同时为空");
        }
        String mode = DELIVERY_STEER.equalsIgnoreCase(delivery) && busy
            ? DELIVERY_STEER : DELIVERY_QUEUE;
        paused.remove(sessionId);
        synchronized (lock(sessionId)) {
            List<Item> items = new ArrayList<>(load(sessionId));
            if (items.size() >= MAX_INBOX_ITEMS) {
                throw new ServiceException(400, "INVALID_ARGUMENT", "排队消息已达上限（" + MAX_INBOX_ITEMS + " 条）");
            }
            Item item = Item.of(text, attachments, modelAttachments, mode);
            if (DELIVERY_QUEUE.equals(mode)) {
                int insertAt = firstQueueIndex(items);
                if (!first) {
                    while (insertAt < items.size()
                            && DELIVERY_QUEUE.equals(items.get(insertAt).delivery())) {
                        insertAt++;
                    }
                }
                items.add(insertAt, item);
            } else {
                items.add(item);
            }
            save(sessionId, items);
        }
        return list(sessionId);
    }

    void applyChange(String sessionId, String itemId, QueueChange.Action action,
                     List<String> orderedIds, boolean busy) {
        if (action == null) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "队列操作不能为空");
        }
        synchronized (lock(sessionId)) {
            List<Item> items = new ArrayList<>(load(sessionId));
            int index = indexOf(items, itemId);
            if (index < 0 && action != QueueChange.Action.REORDER) {
                return;
            }
            Item target = index >= 0 ? items.get(index) : null;
            if (target != null && STATUS_DISPATCHING.equals(target.status())
                    && action != QueueChange.Action.REORDER) {
                throw new ServiceException(409, "INBOX_ITEM_DISPATCHING", "消息正在派发中，请稍后操作");
            }
            switch (action) {
                case REMOVE -> items.remove(index);
                case REQUEUE -> {
                    items.remove(index);
                    items.add(firstQueueIndex(items),
                        target.withDelivery(DELIVERY_QUEUE).withStatus(STATUS_QUEUED));
                }
                case STEER -> {
                    paused.remove(sessionId);
                    items.remove(index);
                    if (busy) {
                        items.add(target.withDelivery(DELIVERY_STEER).withStatus(STATUS_QUEUED));
                    } else {
                        items.add(firstQueueIndex(items),
                            target.withDelivery(DELIVERY_QUEUE).withStatus(STATUS_QUEUED));
                    }
                }
                case REORDER -> reorderQueue(items, orderedIds);
            }
            save(sessionId, items);
        }
    }

    void pauseAndPromote(String sessionId) {
        paused.add(sessionId);
        synchronized (lock(sessionId)) {
            promoteSteersLocked(sessionId, load(sessionId));
        }
    }

    void resume(String sessionId) {
        paused.remove(sessionId);
    }

    void clear(String sessionId) {
        cache.remove(sessionId);
        paused.remove(sessionId);
        locks.remove(sessionId);
    }

    Item claimNext(String sessionId) {
        synchronized (lock(sessionId)) {
            if (paused.contains(sessionId)) {
                return null;
            }
            List<Item> current = load(sessionId);
            promoteSteersLocked(sessionId, current);
            current = load(sessionId);
            Item next = current.stream().filter(SessionInbox::isDispatchable).findFirst().orElse(null);
            if (next == null) {
                return null;
            }
            List<Item> claimed = new ArrayList<>(current.size());
            for (Item item : current) {
                claimed.add(item.id().equals(next.id()) ? item.withStatus(STATUS_DISPATCHING) : item);
            }
            cache.put(sessionId, List.copyOf(claimed));
            return next;
        }
    }

    void complete(String sessionId, String itemId) {
        synchronized (lock(sessionId)) {
            List<Item> current = new ArrayList<>(load(sessionId));
            current.removeIf(item -> item.id().equals(itemId));
            save(sessionId, current);
        }
    }

    boolean fail(String sessionId, Item claimed, Throwable error) {
        String code = error instanceof ServiceException se ? se.getCode() : null;
        boolean retryable = "AGENT_BUSY".equals(code) || "APPROVAL_PENDING".equals(code);
        synchronized (lock(sessionId)) {
            List<Item> current = new ArrayList<>(load(sessionId));
            boolean present = current.stream().anyMatch(item -> item.id().equals(claimed.id()));
            if (!present && retryable) {
                current.add(0, claimed.withStatus(STATUS_QUEUED));
            } else if (present) {
                List<Item> updated = new ArrayList<>(current.size());
                for (Item item : current) {
                    updated.add(item.id().equals(claimed.id())
                        ? item.withStatus(retryable ? STATUS_QUEUED : STATUS_FAILED) : item);
                }
                current = updated;
            }
            save(sessionId, current);
        }
        return retryable;
    }

    boolean hasDispatchable(String sessionId) {
        synchronized (lock(sessionId)) {
            return !paused.contains(sessionId)
                && load(sessionId).stream().anyMatch(SessionInbox::isDispatchable);
        }
    }

    List<UserMessage> admitSteers(String sessionId, Sinks.Many<StreamEvent> toolEvents) {
        try {
            return doAdmitSteers(sessionId, toolEvents);
        } catch (RuntimeException error) {
            log.warn("注入会话引导消息失败 sessionId={}: {}", sessionId, error.getMessage());
            return List.of();
        }
    }

    private List<UserMessage> doAdmitSteers(String sessionId, Sinks.Many<StreamEvent> toolEvents) {
        List<Item> admitted = new ArrayList<>();
        List<UserMessage> messages = new ArrayList<>();
        synchronized (lock(sessionId)) {
            List<Item> current = load(sessionId);
            List<Item> steers = current.stream()
                .filter(item -> DELIVERY_STEER.equals(item.delivery())).toList();
            if (steers.isEmpty()) {
                return List.of();
            }
            for (Item item : steers) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                if (!item.fileIds().isEmpty()) {
                    metadata.put(MediaFileService.FILE_IDS_METADATA, item.fileIds());
                }
                if (!item.modelFileIds().isEmpty() && !item.modelFileIds().equals(item.fileIds())) {
                    metadata.put(MediaFileService.MODEL_FILE_IDS_METADATA, item.modelFileIds());
                }
                UserMessage message = UserMessage.builder()
                    .text(item.text()).metadata(metadata).build();
                try {
                    sessions.appendEvent(SessionEvent.builder()
                        .sessionId(sessionId).message(message).build());
                    messages.add(message);
                    admitted.add(item);
                } catch (RuntimeException error) {
                    log.warn("落库引导消息失败, sessionId={}: {}", sessionId, error.getMessage());
                }
            }
            if (messages.isEmpty()) {
                return List.of();
            }
            Set<String> admittedIds = admitted.stream().map(Item::id).collect(Collectors.toSet());
            save(sessionId, current.stream()
                .filter(item -> !admittedIds.contains(item.id())).toList());
        }
        if (toolEvents != null) {
            emit(toolEvents, StreamEvent.of("inbox.changed", Map.of("count", admitted.size())));
            for (Item item : admitted) {
                Map<String, Object> payload = new LinkedHashMap<>(toMap(item));
                payload.put("attachments", describe(item.fileIds()));
                emit(toolEvents, StreamEvent.of("inbox.steered", Map.of("item", payload)));
            }
        }
        return List.copyOf(messages);
    }

    private List<Map<String, Object>> describe(List<String> fileIds) {
        List<MediaFileService.FileInfo> infos = mediaFiles.describe(fileIds);
        if (infos == null) {
            return List.of();
        }
        return infos.stream().map(info -> {
            Map<String, Object> row = new LinkedHashMap<String, Object>();
            row.put("id", info.id());
            row.put("name", info.name());
            row.put("content_type", info.contentType());
            row.put("size", info.size());
            return row;
        }).toList();
    }

    private List<Item> load(String sessionId) {
        List<Item> cached = cache.get(sessionId);
        if (cached != null) {
            return cached;
        }
        List<Item> loaded = new ArrayList<>();
        List<SessionEvent> events = sessions.getEvents(sessionId,
            EventFilter.builder().eventTypes(Set.of(INBOX_EVENT_TYPE)).lastN(1).build());
        for (SessionEvent event : events) {
            if (event.getPayload() != null
                    && event.getPayload().get("items") instanceof List<?> rawList) {
                for (Object entry : rawList) {
                    if (entry instanceof Map<?, ?> map) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                        loaded.add(fromMap(copy));
                    }
                }
            }
        }
        List<Item> immutable = List.copyOf(loaded);
        cache.put(sessionId, immutable);
        return immutable;
    }

    private void save(String sessionId, List<Item> items) {
        List<Item> snapshot = List.copyOf(items);
        cache.put(sessionId, snapshot);
        try {
            List<Map<String, Object>> encoded = new ArrayList<>(snapshot.size());
            for (Item item : snapshot) {
                encoded.add(toMap(item));
            }
            sessions.appendEvent(SessionEvent.builder()
                .sessionId(sessionId).type(INBOX_EVENT_TYPE)
                .payload(Map.of("items", encoded)).build());
        } catch (RuntimeException error) {
            log.warn("保存会话收件箱快照失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    static Map<String, Object> toMap(Item item) {
        Map<String, Object> map = new LinkedHashMap<>();
        map.put("id", item.id());
        map.put("text", item.text());
        map.put("file_ids", new ArrayList<>(item.fileIds()));
        map.put("model_file_ids", new ArrayList<>(item.modelFileIds()));
        map.put("delivery", item.delivery());
        map.put("created_at", item.createdAt());
        map.put("status", item.status());
        return map;
    }

    static Item fromMap(Map<String, Object> map) {
        List<String> fileIds = map.get("file_ids") instanceof List<?> raw
            ? raw.stream().filter(Objects::nonNull).map(Object::toString).toList() : List.of();
        List<String> modelFileIds = map.get("model_file_ids") instanceof List<?> raw
            ? raw.stream().filter(Objects::nonNull).map(Object::toString).toList() : List.of();
        Object text = map.get("text");
        Object delivery = map.get("delivery");
        Object createdAt = map.get("created_at");
        Object rawStatus = map.get("status");
        String status = rawStatus != null && STATUS_FAILED.equals(rawStatus.toString())
            ? STATUS_FAILED : STATUS_QUEUED;
        return new Item(String.valueOf(map.get("id")), text == null ? "" : text.toString(),
            fileIds, modelFileIds, DELIVERY_STEER.equals(delivery) ? DELIVERY_STEER : DELIVERY_QUEUE,
            createdAt == null ? "" : createdAt.toString(), status);
    }

    private void promoteSteersLocked(String sessionId, List<Item> current) {
        boolean hasSteer = current.stream().anyMatch(item -> DELIVERY_STEER.equals(item.delivery()));
        if (!hasSteer) {
            return;
        }
        List<Item> merged = new ArrayList<>(current.size());
        current.stream().filter(item -> DELIVERY_STEER.equals(item.delivery())).forEach(item ->
            merged.add(item.withDelivery(DELIVERY_QUEUE)));
        current.stream().filter(item -> !DELIVERY_STEER.equals(item.delivery())).forEach(merged::add);
        save(sessionId, merged);
    }

    private static void reorderQueue(List<Item> items, List<String> orderedIds) {
        if (orderedIds == null || orderedIds.isEmpty()) {
            return;
        }
        Map<String, Item> queueById = new LinkedHashMap<>();
        for (Item item : items) {
            if (DELIVERY_QUEUE.equals(item.delivery())) {
                queueById.put(item.id(), item);
            }
        }
        List<Item> ordered = new ArrayList<>();
        for (String id : orderedIds) {
            Item item = queueById.remove(id);
            if (item != null) {
                ordered.add(item);
            }
        }
        ordered.addAll(queueById.values());
        int cursor = 0;
        for (int i = 0; i < items.size(); i++) {
            if (DELIVERY_QUEUE.equals(items.get(i).delivery())) {
                items.set(i, ordered.get(cursor++));
            }
        }
    }

    private static int firstQueueIndex(List<Item> items) {
        for (int i = 0; i < items.size(); i++) {
            if (DELIVERY_QUEUE.equals(items.get(i).delivery())) {
                return i;
            }
        }
        return items.size();
    }

    private static int indexOf(List<Item> items, String id) {
        for (int i = 0; i < items.size(); i++) {
            if (Objects.equals(items.get(i).id(), id)) {
                return i;
            }
        }
        return -1;
    }

    private static boolean isDispatchable(Item item) {
        return DELIVERY_QUEUE.equals(item.delivery()) && STATUS_QUEUED.equals(item.status());
    }

    private Object lock(String sessionId) {
        return locks.computeIfAbsent(sessionId, id -> new Object());
    }

    private static List<String> safeList(List<String> value) {
        return value == null ? List.of() : value;
    }

    private static void emit(Sinks.Many<StreamEvent> sink, StreamEvent event) {
        sink.emitNext(event, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
    }

    record Item(String id, String text, List<String> fileIds, List<String> modelFileIds,
                String delivery, String createdAt, String status) {

        Item {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            modelFileIds = modelFileIds == null ? List.of() : List.copyOf(modelFileIds);
            status = status == null || status.isBlank() ? STATUS_QUEUED : status;
        }

        static Item of(String text, List<String> fileIds, List<String> modelFileIds, String delivery) {
            return new Item(UUID.randomUUID().toString(), text == null ? "" : text,
                fileIds, modelFileIds, delivery, Instant.now().toString(), STATUS_QUEUED);
        }

        Item withDelivery(String nextDelivery) {
            return new Item(id, text, fileIds, modelFileIds, nextDelivery, createdAt, status);
        }

        Item withStatus(String nextStatus) {
            return new Item(id, text, fileIds, modelFileIds, delivery, createdAt, nextStatus);
        }
    }
}
