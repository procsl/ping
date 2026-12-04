package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.Message;

import java.util.List;

/** 会话历史存储：按 sessionId 命名空间隔离的消息树。 */
public interface MessageService {

    record Entry(long sessionId, long id, long parentId, Message message) {
    }

    record QueryResult(long sessionId, long lastId, int total, int limit, List<Entry> items) {
    }

    /** 保存或追加消息；parentId 为 0 时新建历史，否则必须指向同会话中已存在的节点。 */
    long save(long sessionId, long parentId, Message message);

    /** 从最后一条消息沿父节点回溯，取最近 limit 条；total 为链上总条数。 */
    QueryResult query(long sessionId, long lastId, int limit);

    /** 删除指定节点及其后代；recursive 为 false 且存在子节点时报错，返回删除条数。 */
    int delete(long sessionId, long id, boolean recursive);

    /** 恢复从根节点到指定消息的完整链路，仅用于大模型多轮对话上下文。 */
    List<Message> restore(long sessionId, long messageId);
}
