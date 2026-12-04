package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.Message;

import java.util.List;

/** 会话历史存储：按 sessionId 命名空间隔离的消息树。 */
public interface MessageService {

    record Entry(long sessionId, long id, long parentId, long version, Message message) {
    }

    record QueryResult(long sessionId, long lastId, int total, int limit, List<Entry> items) {
    }

    /** 新建消息；等价于 messageId 为 0 的 save。 */
    default long save(long sessionId, long parentId, Message message) {
        return save(sessionId, parentId, 0L, message);
    }

    /**
     * 保存消息：messageId 为 0 时新建，大于 0 时更新已有消息并递增版本号。
     * 同一条消息可在流式输出中多次保存，由乐观锁保护。
     */
    long save(long sessionId, long parentId, long messageId, Message message);

    /** 从最后一条消息沿父节点回溯，取最近 limit 条；total 为链上总条数。 */
    QueryResult query(long sessionId, long lastId, int limit);

    /** 删除指定节点及其后代；recursive 为 false 且存在子节点时报错，返回删除条数。 */
    int delete(long sessionId, long id, boolean recursive);

    /** 恢复从根节点到指定消息的完整链路，仅用于大模型多轮对话上下文。 */
    List<Message> restore(long sessionId, long messageId);
}
