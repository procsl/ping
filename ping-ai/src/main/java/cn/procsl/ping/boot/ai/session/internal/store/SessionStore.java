package cn.procsl.ping.boot.ai.session.internal.store;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.session.SessionRuntimeException;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import cn.procsl.ping.boot.ai.domain.JpaSessionRepository;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SessionStore {

    public static final EventType ERROR_TYPE = EventType.of("PING.AI.ERROR");
    public static final EventType USAGE_TYPE = EventType.of("PING.AI.USAGE");
    public static final EventType CONFIG_TYPE = EventType.of("AI.V2.CONFIG");
    public static final EventType PARTIAL_TYPE = EventType.of("AI.V2.PARTIAL_REPLY");
    public static final String COMMAND_ID_METADATA = "ping.commandId";

    private final SessionService sessions;
    private final SessionRepository repository;

    public SessionStore(SessionService sessions, SessionRepository repository) {
        this.sessions = sessions;
        this.repository = repository;
    }

    public Session require(String sessionId) {
        if (!StringUtils.hasText(sessionId)) {
            throw new SessionRuntimeException("INVALID_INPUT", "sessionId 不能为空");
        }
        Session session = sessions.findById(sessionId);
        if (session == null) {
            throw new SessionRuntimeException("SESSION_NOT_FOUND", "会话不存在: " + sessionId);
        }
        return session;
    }

    public String create(String title, Boolean archived, List<SessionEvent> sourceMessages) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE);
        metadata.put(SessionMetadata.TITLE, StringUtils.hasText(title) ? title.trim() : SessionMetadata.DEFAULT_TITLE);
        if (Boolean.TRUE.equals(archived)) {
            metadata.put(SessionMetadata.ARCHIVED, true);
        }
        Session created = sessions.create(CreateSessionRequest.builder().metadata(metadata).build());
        try {
            if (sourceMessages != null && !sourceMessages.isEmpty()) {
                List<SessionEvent> copies = sourceMessages.stream()
                    .map(event -> SessionEvent.builder()
                        .sessionId(created.id()).message(event.getMessage())
                        .metadata(event.getMetadata()).build())
                    .toList();
                long version = sessions.getEventVersion(created.id());
                if (!sessions.appendEvents(created.id(), copies, version)) {
                    throw new IllegalStateException("复制会话历史消息失败: " + created.id());
                }
            }
        } catch (RuntimeException error) {
            deleteQuietly(created.id());
            throw error;
        }
        return created.id();
    }

    public List<Session> listAgentSessions() {
        return repository.findByMetadata(SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE);
    }

    public void delete(String sessionId) {
        sessions.delete(sessionId);
    }

    public void deleteQuietly(String sessionId) {
        try {
            sessions.delete(sessionId);
        } catch (RuntimeException ignored) {
        }
    }

    public String branchTitle(Session source) {
        Object title = source.metadata() == null ? null : source.metadata().get(SessionMetadata.TITLE);
        return (title == null ? SessionMetadata.DEFAULT_TITLE : title.toString()) + " · 分支";
    }

    public List<SessionEvent> messagePrefix(String sourceId, Integer userMessageIndex) {
        List<SessionEvent> messages = sessions.getEvents(sourceId, EventFilter.builder()
            .eventTypes(Set.of(EventType.MESSAGE)).build());
        if (userMessageIndex == null) {
            return messages;
        }
        if (userMessageIndex < 0) {
            throw new SessionRuntimeException("INVALID_INPUT", "userMessageIndex 不能小于 0");
        }
        int userCount = 0;
        int end = -1;
        for (int i = 0; i < messages.size(); i++) {
            if (messages.get(i).getMessage() instanceof UserMessage) {
                if (userCount == userMessageIndex) {
                    end = findNextUserMessage(messages, i + 1);
                    break;
                }
                userCount++;
            }
        }
        if (end < 0) {
            throw new SessionRuntimeException("MESSAGE_NOT_FOUND", "分支位置的消息不存在: " + userMessageIndex);
        }
        List<SessionEvent> prefix = new ArrayList<>(messages.subList(0, end));
        while (!prefix.isEmpty() && prefix.get(prefix.size() - 1).getMessage() instanceof UserMessage) {
            prefix.remove(prefix.size() - 1);
        }
        return List.copyOf(prefix);
    }

    private static int findNextUserMessage(List<SessionEvent> messages, int from) {
        for (int i = from; i < messages.size(); i++) {
            if (messages.get(i).getMessage() instanceof UserMessage) return i;
        }
        return messages.size();
    }

    public void updateMetadata(String sessionId, String title, Boolean archived) {
        if (title != null && !StringUtils.hasText(title)) {
            throw new SessionRuntimeException("INVALID_INPUT", "title 不能为空");
        }
        if (title == null && archived == null) {
            return;
        }
        Session session = require(sessionId);
        Map<String, Object> metadata = new LinkedHashMap<>(
            session.metadata() == null ? Map.of() : session.metadata());
        if (title != null) {
            metadata.put(SessionMetadata.TITLE, title.trim());
        }
        if (archived != null) {
            metadata.put(SessionMetadata.ARCHIVED, archived);
        }
        repository.save(Session.builder().id(session.id()).createdAt(session.createdAt())
            .expiresAt(session.expiresAt()).metadata(metadata).build());
    }

    public void appendError(String sessionId, String code, String message) {
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(ERROR_TYPE)
            .payload("code", code == null ? "TURN_ERROR" : code)
            .payload("message", message == null ? "" : message).build());
    }

    public void appendUsage(String sessionId, Map<String, Object> payload) {
        if (payload != null && !payload.isEmpty()) {
            sessions.appendEvent(SessionEvent.builder().sessionId(sessionId)
                .type(USAGE_TYPE).payload(payload).build());
        }
    }

    public void appendPartialReply(String sessionId, String text, String reasoning) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("text", text == null ? "" : text);
        if (StringUtils.hasText(reasoning)) payload.put("reasoning", reasoning);
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId)
            .type(PARTIAL_TYPE).payload(payload).build());
    }

    public void appendConfig(String sessionId, Map<String, Object> values, List<String> clear) {
        sessions.appendEvent(SessionEvent.builder().sessionId(sessionId).type(CONFIG_TYPE)
            .payload("values", values == null ? Map.of() : values)
            .payload("clear", clear == null ? List.of() : clear).build());
    }

    public List<SessionEvent> events(String sessionId) {
        return sessions.getEvents(sessionId, EventFilter.all());
    }

    public List<SessionEvent> latestOfType(String sessionId, EventType type, int lastN) {
        return sessions.getEvents(sessionId, EventFilter.builder()
            .eventTypes(Set.of(type)).lastN(lastN).build());
    }


    public record CursorEvent(long cursor, SessionEvent event) {
    }

    public List<CursorEvent> eventsAfter(String sessionId, long afterCursor, int limit) {
        if (repository instanceof JpaSessionRepository jpa) {
            return jpa.findAfter(sessionId, afterCursor, limit).stream()
                .map(item -> new CursorEvent(item.seq(), item.event())).toList();
        }
        List<SessionEvent> all = sessions.getEvents(sessionId, EventFilter.all());
        List<CursorEvent> result = new ArrayList<>();
        for (int i = 0; i < all.size() && result.size() < limit; i++) {
            if (i + 1L > afterCursor) result.add(new CursorEvent(i + 1L, all.get(i)));
        }
        return result;
    }

    public List<CursorEvent> eventsBefore(String sessionId, Long beforeCursor, int limit) {
        if (repository instanceof JpaSessionRepository jpa) {
            return jpa.findBefore(sessionId, beforeCursor, limit).stream()
                .map(item -> new CursorEvent(item.seq(), item.event())).toList();
        }
        List<SessionEvent> all = sessions.getEvents(sessionId, EventFilter.all());
        List<CursorEvent> result = new ArrayList<>();
        for (int i = all.size() - 1; i >= 0 && result.size() < limit; i--) {
            if (beforeCursor == null || i + 1L < beforeCursor) result.add(new CursorEvent(i + 1L, all.get(i)));
        }
        java.util.Collections.reverse(result);
        return result;
    }

    public long latestCursor(String sessionId) {
        if (repository instanceof JpaSessionRepository jpa) {
            return jpa.maxSeq(sessionId);
        }
        return sessions.getEvents(sessionId, EventFilter.all()).size();
    }
}
