package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.Message;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/** 基于内存的会话历史实现，进程重启即失效。 */
@Component("memoryMessageService")
public class MemoryMessageService implements MessageService {

    private final Map<Long, Entry> nodes = new ConcurrentHashMap<>();
    private final Map<Long, Set<Long>> children = new ConcurrentHashMap<>();
    private final AtomicLong sequence = new AtomicLong();
    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    @Override
    public long save(long sessionId, long parentId, Message message) {
        return save(sessionId, parentId, 0L, message);
    }

    @Override
    public long save(long sessionId, long parentId, long messageId, Message message) {
        requireSession(sessionId);
        if (parentId < 0) {
            throw new IllegalArgumentException("parentId 不能为负数: " + parentId);
        }
        if (message == null) {
            throw new IllegalArgumentException("message 不能为空");
        }
        lock.writeLock().lock();
        try {
            if (messageId > 0) {
                Entry existing = require(sessionId, messageId);
                nodes.put(messageId,
                    new Entry(sessionId, messageId, existing.parentId(), existing.version() + 1, message));
                return messageId;
            }
            if (parentId != 0) {
                require(sessionId, parentId);
            }
            long id = sequence.incrementAndGet();
            nodes.put(id, new Entry(sessionId, id, parentId, 0L, message));
            if (parentId != 0) {
                children.computeIfAbsent(parentId, key -> ConcurrentHashMap.newKeySet()).add(id);
            }
            return id;
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public QueryResult query(long sessionId, long lastId, int limit) {
        requireSession(sessionId);
        if (lastId <= 0) {
            throw new IllegalArgumentException("lastId 必须大于 0: " + lastId);
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit 不能为负数: " + limit);
        }
        lock.readLock().lock();
        try {
            require(sessionId, lastId);
            LinkedList<Entry> chain = new LinkedList<>();
            long cursor = lastId;
            while (cursor != 0) {
                Entry entry = nodes.get(cursor);
                if (entry == null || entry.sessionId() != sessionId) {
                    throw new IllegalArgumentException("history id 不存在: " + cursor);
                }
                chain.addFirst(entry);
                cursor = entry.parentId();
            }
            List<Entry> items = new ArrayList<>(
                chain.subList(Math.max(0, chain.size() - limit), chain.size()));
            return new QueryResult(sessionId, lastId, chain.size(), limit, items);
        } finally {
            lock.readLock().unlock();
        }
    }

    @Override
    public int delete(long sessionId, long id, boolean recursive) {
        requireSession(sessionId);
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须大于 0: " + id);
        }
        lock.writeLock().lock();
        try {
            require(sessionId, id);
            if (!recursive && !children.getOrDefault(id, Set.of()).isEmpty()) {
                throw new IllegalStateException("存在子节点，需开启递归删除: " + id);
            }
            List<Long> ids = new ArrayList<>();
            collect(sessionId, id, ids);
            for (long nodeId : ids) {
                Entry removed = nodes.remove(nodeId);
                children.remove(nodeId);
                if (removed != null && removed.parentId() != 0) {
                    Set<Long> siblings = children.get(removed.parentId());
                    if (siblings != null) {
                        siblings.remove(nodeId);
                    }
                }
            }
            return ids.size();
        } finally {
            lock.writeLock().unlock();
        }
    }

    @Override
    public List<Message> restore(long sessionId, long messageId) {
        return query(sessionId, messageId, Integer.MAX_VALUE).items()
            .stream()
            .map(Entry::message)
            .toList();
    }

    private void collect(long sessionId, long id, List<Long> out) {
        out.add(id);
        for (long childId : children.getOrDefault(id, Set.of())) {
            Entry child = nodes.get(childId);
            if (child != null && child.sessionId() == sessionId) {
                collect(sessionId, childId, out);
            }
        }
    }

    private Entry require(long sessionId, long id) {
        Entry entry = nodes.get(id);
        if (entry == null || entry.sessionId() != sessionId) {
            throw new IllegalArgumentException("history id 不存在: " + id);
        }
        return entry;
    }

    private void requireSession(long sessionId) {
        if (sessionId <= 0) {
            throw new IllegalArgumentException("sessionId 必须大于 0: " + sessionId);
        }
    }
}
