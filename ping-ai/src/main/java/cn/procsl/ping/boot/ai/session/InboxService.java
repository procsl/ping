package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.SessionEvent;
import org.springframework.beans.factory.ObjectProvider;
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

    private static final int MAX_INBOX_ITEMS = 50;
    private static final int MAX_MODEL_FILES_PER_MESSAGE = 40;

    private final SessionLifecycleService sessionService;
    private final org.springframework.ai.session.SessionService sessions;
    private final TurnService turns;
    private final MediaFileService mediaFiles;
    private final InboxStore store;
    private final InboxItemCodec codec;
    private final ObjectProvider<ConversationService> conversationProvider;
    private final Map<String, Object> inboxLocks = new ConcurrentHashMap<>();
    private final Set<String> drainingInbox = ConcurrentHashMap.newKeySet();
    private final Set<String> pausedInbox = ConcurrentHashMap.newKeySet();

    @Autowired
    public InboxService(SessionLifecycleService sessionService,
                        org.springframework.ai.session.SessionService sessions,
                        TurnService turns,
                        MediaFileService mediaFiles,
                        InboxStore store,
                        InboxItemCodec codec,
                        ObjectProvider<ConversationService> conversationProvider) {
        this.sessionService = sessionService;
        this.sessions = sessions;
        this.turns = turns;
        this.mediaFiles = mediaFiles;
        this.store = store;
        this.codec = codec;
        this.conversationProvider = conversationProvider;
    }

    public List<InboxItem> inbox(String sessionId) {
        sessionService.requireSession(sessionId);
        synchronized (inboxLock(sessionId)) {
            return store.load(sessionId);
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
            List<InboxItem> list = new ArrayList<>(store.load(sessionId));
            if (list.size() >= MAX_INBOX_ITEMS) {
                throw new ServiceException(400, "INVALID_ARGUMENT", "排队消息已达上限（" + MAX_INBOX_ITEMS + " 条）");
            }
            InboxItem item = InboxItem.of(text, attachments, modelAttachments, mode);
            if (InboxItem.DELIVERY_QUEUE.equals(mode)) {
                int insertAt = firstQueueIndex(list);
                if (!first) {
                    while (insertAt < list.size()
                            && InboxItem.DELIVERY_QUEUE.equals(list.get(insertAt).delivery())) {
                        insertAt++;
                    }
                }
                list.add(insertAt, item);
            } else {
                list.add(item);
            }
            store.save(sessionId, list);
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
            List<InboxItem> list = new ArrayList<>(store.load(sessionId));
            int index = -1;
            for (int i = 0; i < list.size(); i++) {
                if (list.get(i).id().equals(itemId)) {
                    index = i;
                    break;
                }
            }
            if (index < 0 && !"reorder".equals(action)) {
                return list;
            }
            InboxItem target = index >= 0 ? list.get(index) : null;
            String currentAction = action == null ? "" : action;
            if (target != null && InboxItem.STATUS_DISPATCHING.equals(target.status())
                    && !"reorder".equals(currentAction)) {
                throw new ServiceException(409, "INBOX_ITEM_DISPATCHING", "消息正在派发中，请稍后操作");
            }
            switch (currentAction) {
                case "remove", "undo" -> list.remove(index);
                case "to_queue", "retry" -> {
                    list.remove(index);
                    list.add(firstQueueIndex(list),
                        target.withDelivery(InboxItem.DELIVERY_QUEUE).withStatus(InboxItem.STATUS_QUEUED));
                    changedDelivery = true;
                }
                case "steer_now" -> {
                    pausedInbox.remove(sessionId);
                    list.remove(index);
                    if (isSessionBusy(sessionId)) {
                        list.add(target.withDelivery(InboxItem.DELIVERY_STEER).withStatus(InboxItem.STATUS_QUEUED));
                        changedDelivery = true;
                    } else {
                        list.add(firstQueueIndex(list),
                            target.withDelivery(InboxItem.DELIVERY_QUEUE).withStatus(InboxItem.STATUS_QUEUED));
                        changedDelivery = true;
                    }
                }
                case "reorder" -> reorderQueue(list, orderedIds);
                default -> throw new ServiceException(400, "INVALID_ARGUMENT", "不支持的队列操作: " + action);
            }
            store.save(sessionId, list);
        }
        if (changedDelivery || "steer_now".equals(action) || "retry".equals(action)) {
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
        store.clear(sessionId);
        pausedInbox.remove(sessionId);
        inboxLocks.remove(sessionId);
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

    public void scheduleDrainCheck(String sessionId) {
        Thread.startVirtualThread(() -> ensureInboxDrain(sessionId));
    }

    private List<Message> doAdmitSteers(String sessionId, Sinks.Many<StreamEvent> toolEvents) {
        List<InboxItem> admitted = new ArrayList<>();
        List<UserMessage> messages = new ArrayList<>();
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> current = store.load(sessionId);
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
            store.save(sessionId, next);
        }
        if (toolEvents != null) {
            emitToolEvent(toolEvents, StreamEvent.of("inbox.changed", Map.of("count", admitted.size())));
            for (InboxItem item : admitted) {
                Map<String, Object> payload = new LinkedHashMap<>(codec.toMap(item));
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

    private static void reorderQueue(List<InboxItem> list, List<String> orderedIds) {
        if (orderedIds == null || orderedIds.isEmpty()) {
            return;
        }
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

    private boolean isSessionBusy(String sessionId) {
        try {
            TurnStatus status = turns.status(sessionId);
            return status != null && (status.isRunning() || status.isParked());
        } catch (RuntimeException error) {
            return false;
        }
    }

    private void promoteSteersToQueue(String sessionId) {
        synchronized (inboxLock(sessionId)) {
            List<InboxItem> current = store.load(sessionId);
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
            List<InboxItem> merged = new ArrayList<>(steers.size() + queues.size());
            merged.addAll(steers);
            merged.addAll(queues);
            store.save(sessionId, merged);
        }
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
                        List<InboxItem> items = store.load(sessionId);
                        restart = !pausedInbox.contains(sessionId)
                            && (items.stream().anyMatch(InboxService::isDispatchable)
                                || (!isSessionBusy(sessionId) && items.stream()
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
                List<InboxItem> current = store.load(sessionId);
                Optional<InboxItem> found = current.stream()
                    .filter(InboxService::isDispatchable)
                    .findFirst();
                if (found.isEmpty()) {
                    return;
                }
                next = found.get();
                List<InboxItem> claimed = new ArrayList<>();
                for (InboxItem item : current) {
                    claimed.add(item.id().equals(next.id())
                        ? item.withStatus(InboxItem.STATUS_DISPATCHING) : item);
                }
                store.cacheOnly(sessionId, claimed);
            }
            final String claimedId = next.id();
            try {
                ConversationService conversation = conversationProvider.getObject();
                if (conversation == null) {
                    throw new IllegalStateException("会话执行服务未初始化");
                }
                Flux<StreamEvent> turn = conversation.executeQueuedTurn(
                    sessionId, next.text(), next.fileIds(), next.modelFileIds());
                turn.then().block(Duration.ofMinutes(30));
                synchronized (inboxLock(sessionId)) {
                    List<InboxItem> current = new ArrayList<>(store.load(sessionId));
                    current.removeIf(item -> claimedId.equals(item.id()));
                    store.save(sessionId, current);
                }
            } catch (RuntimeException error) {
                String code = error instanceof ServiceException se ? se.getCode() : "";
                boolean retryable = "AGENT_BUSY".equals(code) || "APPROVAL_PENDING".equals(code);
                synchronized (inboxLock(sessionId)) {
                    List<InboxItem> current = new ArrayList<>(store.load(sessionId));
                    boolean present = current.stream().anyMatch(i -> claimedId.equals(i.id()));
                    if (!present && retryable) {
                        current.add(0, next.withStatus(InboxItem.STATUS_QUEUED));
                    } else if (present) {
                        List<InboxItem> updated = new ArrayList<>(current.size());
                        for (InboxItem item : current) {
                            updated.add(claimedId.equals(item.id())
                                ? item.withStatus(retryable
                                    ? InboxItem.STATUS_QUEUED : InboxItem.STATUS_FAILED)
                                : item);
                        }
                        current = updated;
                    }
                    store.save(sessionId, current);
                }
                if (retryable) {
                    Thread.sleep(300);
                } else {
                    org.slf4j.LoggerFactory.getLogger(InboxService.class)
                        .warn("队列消息执行失败，已保留为 failed 状态 sessionId={}: {}", sessionId, error.getMessage());
                    Thread.sleep(200);
                }
            }
        }
    }

    private static boolean isDispatchable(InboxItem item) {
        return InboxItem.DELIVERY_QUEUE.equals(item.delivery())
            && InboxItem.STATUS_QUEUED.equals(item.status());
    }

    private static void emitToolEvent(Sinks.Many<StreamEvent> sink, StreamEvent event) {
        sink.emitNext(event, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
    }
}
