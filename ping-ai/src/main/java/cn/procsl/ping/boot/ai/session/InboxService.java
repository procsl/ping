package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

@Service
public class InboxService {

    private static final EventType INBOX_EVENT_TYPE = EventType.of("PING.AI.INBOX");
    private static final int MAX_INBOX_ITEMS = 50;
    private static final int MAX_MODEL_FILES_PER_MESSAGE = 40;

    private final SessionLifecycleService sessionService;
    private final org.springframework.ai.session.SessionService sessions;
    private final TurnService turns;
    private final MediaFileService mediaFiles;
    private ConversationService conversationService;
    private final Map<String, List<InboxItem>> inboxCache = new ConcurrentHashMap<>();
    private final Map<String, Object> inboxLocks = new ConcurrentHashMap<>();
    private final Set<String> drainingInbox = ConcurrentHashMap.newKeySet();
    private final Set<String> pausedInbox = ConcurrentHashMap.newKeySet();

    public InboxService(SessionLifecycleService sessionService,
                        org.springframework.ai.session.SessionService sessions,
                        TurnService turns,
                        MediaFileService mediaFiles) {
        this.sessionService = sessionService;
        this.sessions = sessions;
        this.turns = turns;
        this.mediaFiles = mediaFiles;
    }

    @Autowired
    public void setConversationService(ConversationService conversationService) {
        this.conversationService = conversationService;
    }

    public List<InboxItem> inbox(String sessionId) {
        sessionService.requireSession(sessionId);
        synchronized (inboxLock(sessionId)) {
            return List.copyOf(loadInboxLocked(sessionId));
        }
    }

    public List<InboxItem> addInbox(String sessionId, String text, List<String> fileIds,
                                    List<String> modelFileIds, String delivery, boolean first) {
        sessionService.requireSession(sessionId);
        List<String> attachments = mediaFiles != null ? mediaFiles.validateForModel(fileIds) : List.of();
        List<String> modelAttachments = mediaFiles != null && modelFileIds != null
            ? mediaFiles.validateForModel(modelFileIds, MAX_MODEL_FILES_PER_MESSAGE) : List.of();
        if (!StringUtils.hasText(text) && attachments.isEmpty()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "提示词和附件不能同时为空");
        }
        boolean busy = isSessionBusy(sessionId);
        String mode = InboxItem.DELIVERY_STEER.equalsIgnoreCase(delivery) && busy
            ? InboxItem.DELIVERY_STEER : InboxItem.DELIVERY_QUEUE;
        pausedInbox.remove(sessionId);
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> list = new ArrayList<>(loadInboxLocked(sessionId));
            if (list.size() >= MAX_INBOX_ITEMS) {
                throw new ServiceException(400, "INVALID_ARGUMENT", "排队消息已达上限（" + MAX_INBOX_ITEMS + " 条）");
            }
            InboxItem item = InboxItem.of(text, attachments, modelAttachments, mode);
            if (InboxItem.DELIVERY_QUEUE.equals(mode)) {
                int insertAt = list.size();
                for (int i = 0; i < list.size(); i++) {
                    if (InboxItem.DELIVERY_QUEUE.equals(list.get(i).delivery())) {
                        insertAt = i;
                        if (!first) {
                            while (insertAt < list.size()
                                && InboxItem.DELIVERY_QUEUE.equals(list.get(insertAt).delivery())) {
                                insertAt++;
                            }
                        }
                        break;
                    }
                }
                list.add(insertAt, item);
            } else {
                list.add(item);
            }
            inboxCache.put(sessionId, List.copyOf(list));
            saveInboxSnapshot(sessionId, list);
        }
        if (InboxItem.DELIVERY_QUEUE.equals(mode)) {
            ensureInboxDrain(sessionId);
        }
        return inbox(sessionId);
    }

    public List<InboxItem> inboxAction(String sessionId, String itemId, String action,
                                       List<String> orderedIds) {
        sessionService.requireSession(sessionId);
        boolean changedDelivery = false;
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> list = new ArrayList<>(loadInboxLocked(sessionId));
            int index = -1;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id().equals(itemId)) {
                    index = i;
                    break;
                }
            }
            if (index < 0) {
                return List.copyOf(list);
            }
            InboxItem target = list.get(index);
            switch (action == null ? "" : action) {
                case "remove", "undo" -> list.remove(index);
                case "to_queue" -> {
                    list.remove(index);
                    list.add(firstQueueIndex(list), target.withDelivery(InboxItem.DELIVERY_QUEUE));
                    changedDelivery = true;
                }
                case "steer_now" -> {
                    pausedInbox.remove(sessionId);
                    list.remove(index);
                    if (isSessionBusy(sessionId)) {
                        list.add(target.withDelivery(InboxItem.DELIVERY_STEER));
                        changedDelivery = true;
                    } else {
                        list.add(firstQueueIndex(list), target.withDelivery(InboxItem.DELIVERY_QUEUE));
                        changedDelivery = true;
                    }
                }
                case "reorder" -> {
                    if (orderedIds != null && !orderedIds.isEmpty()) {
                        Map<String, InboxItem> queueById = new LinkedHashMap<>();
                        for (InboxItem item : list) {
                            if (InboxItem.DELIVERY_QUEUE.equals(item.delivery())) {
                                queueById.put(item.id(), item);
                            }
                        }
                        List<InboxItem> ordered = new ArrayList<>();
                        for (String id : orderedIds) {
                            InboxItem item = queueById.remove(id);
                            if (item != null) {
                                ordered.add(item);
                            }
                        }
                        ordered.addAll(queueById.values());
                        int cursor = 0;
                        for (int i = 0; i < list.size(); i++) {
                            if (InboxItem.DELIVERY_QUEUE.equals(list.get(i).delivery())) {
                                list.set(i, ordered.get(cursor++));
                            }
                        }
                    }
                }
                default -> throw new ServiceException(400, "INVALID_ARGUMENT", "不支持的队列操作: " + action);
            }
            inboxCache.put(sessionId, List.copyOf(list));
            saveInboxSnapshot(sessionId, list);
        }
        if (changedDelivery || "steer_now".equals(action)) {
            ensureInboxDrain(sessionId);
        }
        return inbox(sessionId);
    }

    public void resume(String sessionId) {
        pausedInbox.remove(sessionId);
    }

    public void pauseAndPromote(String sessionId) {
        pausedInbox.add(sessionId);
        promoteSteersToQueue(sessionId);
    }

    public void clear(String sessionId) {
        inboxCache.remove(sessionId);
        pausedInbox.remove(sessionId);
        inboxLocks.remove(sessionId);
    }

    private static int firstQueueIndex(List<InboxItem> list) {
        for (int i = 0; i < list.size(); i++) {
            if (InboxItem.DELIVERY_QUEUE.equals(list.get(i).delivery())) {
                return i;
            }
        }
        return list.size();
    }

    private Object inboxLock(String sessionId) {
        return inboxLocks.computeIfAbsent(sessionId, id -> new Object());
    }

    private List<InboxItem> loadInboxLocked(String sessionId) {
        List<InboxItem> cached = inboxCache.get(sessionId);
        if (cached != null) {
            return cached;
        }
        List<InboxItem> loaded = new ArrayList<>();
        List<SessionEvent> events = sessions.getEvents(sessionId,
            EventFilter.builder()
                .eventTypes(Set.of(INBOX_EVENT_TYPE)).lastN(1).build());
        for (SessionEvent event : events) {
            if (event.getPayload() != null
                && event.getPayload().get("items") instanceof List<?> rawList) {
                for (Object entry : rawList) {
                    if (entry instanceof Map<?, ?> map) {
                        Map<String, Object> copy = new LinkedHashMap<>();
                        map.forEach((k, v) -> copy.put(String.valueOf(k), v));
                        loaded.add(InboxItem.fromMap(copy));
                    }
                }
            }
        }
        List<InboxItem> immutable = List.copyOf(loaded);
        inboxCache.put(sessionId, immutable);
        return immutable;
    }

    private void saveInboxSnapshot(String sessionId, List<InboxItem> items) {
        try {
            sessions.appendEvent(SessionEvent.builder()
                .sessionId(sessionId)
                .type(INBOX_EVENT_TYPE)
                .payload(Map.of("items", items.stream().map(InboxItem::toMap).toList()))
                .build());
        } catch (RuntimeException error) {
            org.slf4j.LoggerFactory.getLogger(InboxService.class)
                .warn("保存会话收件箱快照失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    private boolean isSessionBusy(String sessionId) {
        try {
            TurnStatus status = turns.status(sessionId);
            return status != null && (status.isRunning() || status.isParked());
        } catch (RuntimeException error) {
            return false;
        }
    }

    public List<Message> admitSteers(String sessionId, Sinks.Many<StreamEvent> toolEvents) {
        try {
            return doAdmitSteers(sessionId, toolEvents);
        } catch (RuntimeException error) {
            org.slf4j.LoggerFactory.getLogger(InboxService.class)
                .warn("注入会话引导消息失败 sessionId={}: {}", sessionId, error.getMessage());
            return List.of();
        }
    }

    private List<Message> doAdmitSteers(String sessionId, Sinks.Many<StreamEvent> toolEvents) {
        List<InboxItem> admitted = new ArrayList<>();
        List<UserMessage> messages = new ArrayList<>();
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> current = loadInboxLocked(sessionId);
            List<InboxItem> steers = current.stream()
                .filter(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()))
                .toList();
            if (steers.isEmpty()) {
                return List.of();
            }
            for (InboxItem item : steers) {
                Map<String, Object> metadata = new LinkedHashMap<>();
                if (!item.fileIds().isEmpty()) {
                    metadata.put(MediaFileService.FILE_IDS_METADATA, item.fileIds());
                }
                if (!item.modelFileIds().isEmpty()
                    && !item.modelFileIds().equals(item.fileIds())) {
                    metadata.put(MediaFileService.MODEL_FILE_IDS_METADATA, item.modelFileIds());
                }
                UserMessage message = UserMessage.builder()
                    .text(item.text())
                    .metadata(metadata)
                    .build();
                try {
                    sessions.appendEvent(SessionEvent.builder()
                        .sessionId(sessionId).message(message).build());
                    messages.add(message);
                    admitted.add(item);
                } catch (RuntimeException error) {
                    org.slf4j.LoggerFactory.getLogger(InboxService.class)
                        .warn("落库引导消息失败, sessionId={}: {}", sessionId, error.getMessage());
                }
            }
            if (messages.isEmpty()) {
                return List.of();
            }
            Set<String> admittedIds = admitted.stream().map(InboxItem::id).collect(Collectors.toSet());
            List<InboxItem> next = current.stream()
                .filter(item -> !admittedIds.contains(item.id()))
                .toList();
            inboxCache.put(sessionId, List.copyOf(next));
            saveInboxSnapshot(sessionId, next);
        }
        if (toolEvents != null) {
            emitToolEvent(toolEvents, StreamEvent.of("inbox.changed", Map.of("count", admitted.size())));
            for (InboxItem item : admitted) {
                Map<String, Object> payload = new LinkedHashMap<>(item.toMap());
                payload.put("attachments", mediaFiles == null ? List.of()
                    : mediaFiles.describe(item.fileIds()).stream()
                        .map(f -> {
                            Map<String, Object> m = new LinkedHashMap<>();
                            m.put("id", f.id());
                            m.put("name", f.name());
                            m.put("content_type", f.contentType());
                            m.put("size", f.size());
                            return m;
                        }).toList());
                emitToolEvent(toolEvents, StreamEvent.of("inbox.steered", Map.of("item", payload)));
            }
        }
        return List.copyOf(messages);
    }

    private void promoteSteersToQueue(String sessionId) {
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> current = new ArrayList<>(loadInboxLocked(sessionId));
            boolean hasSteer = current.stream()
                .anyMatch(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()));
            if (!hasSteer) {
                return;
            }
            List<InboxItem> steers = current.stream()
                .filter(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()))
                .map(item -> item.withDelivery(InboxItem.DELIVERY_QUEUE))
                .toList();
            List<InboxItem> queues = current.stream()
                .filter(item -> !InboxItem.DELIVERY_STEER.equals(item.delivery()))
                .toList();
            List<InboxItem> merged = new ArrayList<>();
            merged.addAll(steers);
            merged.addAll(queues);
            inboxCache.put(sessionId, List.copyOf(merged));
            saveInboxSnapshot(sessionId, merged);
        }
    }

    public void scheduleDrainCheck(String sessionId) {
        Thread.startVirtualThread(() -> ensureInboxDrain(sessionId));
    }

    private void ensureInboxDrain(String sessionId) {
        if (pausedInbox.contains(sessionId)) {
            return;
        }
        if (!drainingInbox.add(sessionId)) {
            return;
        }
        Thread.startVirtualThread(() -> {
            try {
                runInboxDrainLoop(sessionId);
            } catch (Exception error) {
                org.slf4j.LoggerFactory.getLogger(InboxService.class)
                    .debug("队列派发结束 sessionId={}: {}", sessionId, error.getMessage());
            } finally {
                drainingInbox.remove(sessionId);
                boolean restart = false;
                try {
                    synchronized (inboxLock(sessionId)) {
                        restart = !pausedInbox.contains(sessionId)
                            && (loadInboxLocked(sessionId).stream()
                                .anyMatch(item -> InboxItem.DELIVERY_QUEUE.equals(item.delivery()))
                                || (!isSessionBusy(sessionId) && loadInboxLocked(sessionId).stream()
                                    .anyMatch(item -> InboxItem.DELIVERY_STEER.equals(item.delivery()))));
                    }
                } catch (RuntimeException error) {
                    org.slf4j.LoggerFactory.getLogger(InboxService.class)
                        .debug("检查会话收件箱续跑跳过 sessionId={}: {}", sessionId, error.getMessage());
                }
                if (restart) {
                    ensureInboxDrain(sessionId);
                }
            }
        });
    }

    private void runInboxDrainLoop(String sessionId) throws InterruptedException {
        long maxDeadline = System.currentTimeMillis() + 6 * 60 * 60 * 1000L;
        while (System.currentTimeMillis() < maxDeadline) {
            if (pausedInbox.contains(sessionId)) {
                return;
            }
            if (isSessionBusy(sessionId)) {
                Thread.sleep(200);
                continue;
            }
            promoteSteersToQueue(sessionId);
            InboxItem next;
            synchronized (inboxLock(sessionId)) {
                if (pausedInbox.contains(sessionId)) {
                    return;
                }
                List<InboxItem> current = loadInboxLocked(sessionId);
                Optional<InboxItem> found = current.stream()
                    .filter(item -> InboxItem.DELIVERY_QUEUE.equals(item.delivery()))
                    .findFirst();
                if (found.isEmpty()) {
                    return;
                }
                next = found.get();
                final String claimedId = next.id();
                List<InboxItem> remaining = current.stream()
                    .filter(item -> !item.id().equals(claimedId))
                    .toList();
                inboxCache.put(sessionId, remaining);
                saveInboxSnapshot(sessionId, remaining);
            }
            try {
                if (conversationService == null) {
                    return;
                }
                Flux<StreamEvent> turn = conversationService.executeQueuedTurn(
                    sessionId, next.text(), next.fileIds(), next.modelFileIds());
                turn.then().block(Duration.ofMinutes(30));
            } catch (RuntimeException error) {
                String code = error instanceof ServiceException se ? se.getCode() : "";
                if ("AGENT_BUSY".equals(code) || "APPROVAL_PENDING".equals(code)) {
                    synchronized (inboxLock(sessionId)) {
                        List<InboxItem> current = new ArrayList<>(loadInboxLocked(sessionId));
                        if (current.stream().noneMatch(i -> i.id().equals(next.id()))) {
                            current.add(0, next);
                            inboxCache.put(sessionId, List.copyOf(current));
                            saveInboxSnapshot(sessionId, current);
                        }
                    }
                    Thread.sleep(300);
                } else {
                    org.slf4j.LoggerFactory.getLogger(InboxService.class)
                        .warn("队列消息执行失败 sessionId={}: {}", sessionId, error.getMessage());
                    Thread.sleep(200);
                }
            }
        }
    }

    private static void emitToolEvent(Sinks.Many<StreamEvent> sink, StreamEvent event) {
        sink.emitNext(event, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
    }
}
