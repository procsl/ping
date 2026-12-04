package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.domain.repository.MessageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;

/** 基于 MessageRepository 持久化的 MessageService 实现。 */
@Component("jpaMessageService")
@Primary
@RequiredArgsConstructor
@Transactional
public class JpaMessageService implements MessageService {

    private final MessageRepository repository;
    private final ObjectMapper objectMapper;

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
        if (messageId > 0) {
            cn.procsl.ping.boot.ai.domain.Message entity = require(sessionId, messageId);
            entity.setContent(encode(message));
            return repository.save(entity).getId();
        }
        if (parentId != 0) {
            require(sessionId, parentId);
        }
        cn.procsl.ping.boot.ai.domain.Message entity = new cn.procsl.ping.boot.ai.domain.Message();
        entity.setSessionId(sessionId);
        entity.setParentId(parentId);
        entity.setContent(encode(message));
        entity.setStatus(cn.procsl.ping.boot.ai.domain.Message.Status.COMPLETED);
        entity.setCreateDate(java.time.LocalDateTime.now());
        return repository.save(entity).getId();
    }

    @Override
    @Transactional(readOnly = true)
    public QueryResult query(long sessionId, long lastId, int limit) {
        requireSession(sessionId);
        if (lastId <= 0) {
            throw new IllegalArgumentException("lastId 必须大于 0: " + lastId);
        }
        if (limit < 0) {
            throw new IllegalArgumentException("limit 不能为负数: " + limit);
        }
        require(sessionId, lastId);

        LinkedList<Entry> chain = new LinkedList<>();
        long cursor = lastId;
        while (cursor != 0) {
            cn.procsl.ping.boot.ai.domain.Message entity = require(sessionId, cursor);
            chain.addFirst(toEntry(entity));
            cursor = entity.getParentId();
        }
        int size = limit;
        List<Entry> items = new ArrayList<>(chain.subList(Math.max(0, chain.size() - size), chain.size()));
        return new QueryResult(sessionId, lastId, chain.size(), limit, items);
    }

    @Override
    public int delete(long sessionId, long id, boolean recursive) {
        requireSession(sessionId);
        if (id <= 0) {
            throw new IllegalArgumentException("id 必须大于 0: " + id);
        }
        require(sessionId, id);
        if (!recursive && hasChildren(sessionId, id)) {
            throw new IllegalStateException("存在子节点，需开启递归删除: " + id);
        }
        List<Long> ids = new ArrayList<>();
        collect(sessionId, id, ids);
        repository.deleteAllById(ids);
        return ids.size();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Message> restore(long sessionId, long messageId) {
        return query(sessionId, messageId, Integer.MAX_VALUE).items()
            .stream()
            .map(Entry::message)
            .toList();
    }

    private void collect(long sessionId, long parentId, List<Long> out) {
        out.add(parentId);
        repository.findAll((root, query, cb) -> cb.and(
            cb.equal(root.get("sessionId"), sessionId),
            cb.equal(root.get("parentId"), parentId)))
            .forEach(child -> collect(sessionId, child.getId(), out));
    }

    private boolean hasChildren(long sessionId, long parentId) {
        return repository.count((root, query, cb) -> cb.and(
            cb.equal(root.get("sessionId"), sessionId),
            cb.equal(root.get("parentId"), parentId))) > 0;
    }

    private cn.procsl.ping.boot.ai.domain.Message require(long sessionId, long id) {
        cn.procsl.ping.boot.ai.domain.Message entity = repository.findById(id)
            .orElseThrow(() -> new IllegalArgumentException("history id 不存在: " + id));
        if (entity.getSessionId() != sessionId) {
            throw new IllegalArgumentException("history id 不存在: " + id);
        }
        return entity;
    }

    private void requireSession(long sessionId) {
        if (sessionId <= 0) {
            throw new IllegalArgumentException("sessionId 必须大于 0: " + sessionId);
        }
    }

    private String encode(org.springframework.ai.chat.messages.Message message) {
        String type = switch (message) {
            case SystemMessage ignored -> "SYSTEM";
            case UserMessage ignored -> "USER";
            case AssistantMessage ignored -> "ASSISTANT";
            default -> throw new IllegalArgumentException("不支持的消息类型: " + message.getClass().getName());
        };
        return objectMapper.writeValueAsString(Map.of("type", type, "text", message.getText()));
    }

    private Entry toEntry(cn.procsl.ping.boot.ai.domain.Message entity) {
        JsonNode node = objectMapper.readTree(entity.getContent());
        String text = node.path("text").asString();
        org.springframework.ai.chat.messages.Message message = switch (node.path("type").asString()) {
            case "SYSTEM" -> new SystemMessage(text);
            case "USER" -> new UserMessage(text);
            case "ASSISTANT" -> new AssistantMessage(text);
            default -> throw new IllegalStateException("未知消息类型: " + node.path("type").asString());
        };
        return new Entry(entity.getSessionId(), entity.getId(), entity.getParentId(), entity.getVersion(), message);
    }
}
