package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.JpaSessionRepository;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 会话持久化服务：消息事件与当前 Agent 状态都落在 JPA 会话存储中。 */
@Service
public class AgentSessionService {

    private static final String STATE = "state";

    private final JpaSessionRepository sessions;

    public AgentSessionService(JpaSessionRepository sessions) {
        this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
    }

    public List<Message> messages(String sessionId) {
        return sessions.findEvents(requireId(sessionId), EventFilter.active()).stream()
            .filter(SessionEvent::hasMessage)
            .map(SessionEvent::getMessage)
            .toList();
    }

    public void append(String sessionId, Message message) {
        Objects.requireNonNull(message, "message 不能为空");
        String id = requireId(sessionId);
        sessions.appendEvent(SessionEvent.builder()
            .id(UUID.randomUUID().toString())
            .sessionId(id)
            .timestamp(Instant.now())
            .message(message)
            .build());
    }

    public void state(String sessionId, AgentState state) {
        Objects.requireNonNull(state, "state 不能为空");
        String id = requireId(sessionId);
        Session session = sessions.findById(id);
        if (session == null) {
            throw new IllegalArgumentException("会话不存在: " + id);
        }
        Map<String, Object> metadata = new LinkedHashMap<>(
            session.metadata() == null ? Map.of() : session.metadata());
        metadata.put(STATE, state.type());
        sessions.save(Session.builder()
            .id(session.id())
            .createdAt(session.createdAt())
            .expiresAt(session.expiresAt())
            .metadata(metadata)
            .build());
    }

    public void reply(String sessionId, AssistantMessage message) {
        Objects.requireNonNull(message, "message 不能为空");
        append(sessionId, message);
        state(sessionId, new AgentState(message.hasToolCalls()
            ? "WAITING_TOOL_APPROVAL" : "COMPLETED"));
    }

    private static String requireId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        return sessionId;
    }
}
