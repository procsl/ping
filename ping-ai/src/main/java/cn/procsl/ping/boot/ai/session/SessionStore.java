package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.common.SessionMetadata;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

class SessionStore {

    private static final int MAX_TITLE_LENGTH = 200;
    private static final Set<EventType> TIMELINE_TYPES = Set.of(
        EventType.MESSAGE, EventType.of("PING.AI.ERROR"), EventType.of("PING.AI.USAGE"));

    private final SessionService sessions;
    private final SessionRepository repository;
    private final TurnService turns;

    SessionStore(SessionService sessions, SessionRepository repository, TurnService turns) {
        this.sessions = Objects.requireNonNull(sessions, "sessions 不能为空");
        this.repository = Objects.requireNonNull(repository, "sessionRepository 不能为空");
        this.turns = Objects.requireNonNull(turns, "turns 不能为空");
    }

    Session create(String title, Boolean archived) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE);
        metadata.put(SessionMetadata.TITLE, title == null || title.isBlank()
            ? SessionMetadata.DEFAULT_TITLE : title.trim());
        if (Boolean.TRUE.equals(archived)) {
            metadata.put(SessionMetadata.ARCHIVED, true);
        }
        return sessions.create(CreateSessionRequest.builder().metadata(metadata).build());
    }

    Session require(String sessionId) {
        requireId(sessionId);
        Session session = sessions.findById(sessionId);
        if (session == null) {
            throw new ServiceException(404, "SESSION_NOT_FOUND", "会话不存在: " + sessionId);
        }
        return session;
    }

    List<Session> allSorted() {
        return sessions.findByMetadata(SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE).stream()
            .sorted(Comparator.comparing(Session::createdAt).reversed())
            .toList();
    }

    Session latest(boolean includeArchived) {
        return allSorted().stream()
            .filter(session -> includeArchived || !isArchived(session))
            .findFirst()
            .orElse(null);
    }

    Session updateMetadata(String sessionId, String title, Boolean archived) {
        Session session = require(sessionId);
        if (title != null) {
            validateTitle(title);
        }
        if (title == null && archived == null) {
            return session;
        }
        Map<String, Object> metadata = session.metadata() == null
            ? new LinkedHashMap<>() : new LinkedHashMap<>(session.metadata());
        if (title != null) {
            metadata.put(SessionMetadata.TITLE, title.trim());
        }
        if (archived != null) {
            if (archived) {
                metadata.put(SessionMetadata.ARCHIVED, true);
            } else {
                metadata.remove(SessionMetadata.ARCHIVED);
            }
        }
        return repository.save(Session.builder()
            .id(session.id())
            .createdAt(session.createdAt())
            .expiresAt(session.expiresAt())
            .metadata(metadata)
            .build());
    }

    Session generateTitle(String sessionId) {
        Session session = require(sessionId);
        String text = timelineEvents(sessionId).stream()
            .map(SessionEvent::getMessage)
            .filter(UserMessage.class::isInstance)
            .map(UserMessage.class::cast)
            .map(UserMessage::getText)
            .filter(StringUtils::hasText)
            .findFirst()
            .orElse("");
        String line = text.lines()
            .map(String::trim)
            .filter(StringUtils::hasText)
            .findFirst()
            .map(value -> value.replaceAll("\\s+", " "))
            .orElse("");
        if (line.isEmpty()) {
            return session;
        }
        int length = line.codePointCount(0, line.length());
        int end = line.offsetByCodePoints(0, Math.min(length, 40));
        return updateMetadata(sessionId, line.substring(0, end), null);
    }

    void delete(String sessionId) {
        require(sessionId);
        requireIdle(sessionId);
        sessions.delete(sessionId);
    }

    void requireIdle(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        if (status != null && (status.isRunning() || status.isParked())) {
            throw new ServiceException(409, "SESSION_BUSY",
                "会话正在运行或等待审批，无法操作: " + sessionId);
        }
    }

    List<SessionEvent> timelineEvents(String sessionId) {
        EventFilter filter = EventFilter.builder()
            .activeView(true)
            .eventTypes(TIMELINE_TYPES)
            .build();
        return sessions.getEvents(sessionId, filter);
    }

    List<SessionEvent> prefixEvents(String sessionId, int userMessageIndex, boolean includeTarget) {
        if (userMessageIndex < 0) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "userMessageIndex 不能小于 0");
        }
        List<SessionEvent> prefix = new ArrayList<>();
        int index = 0;
        for (SessionEvent event : timelineEvents(sessionId)) {
            if (event.hasMessage() && event.getMessage() instanceof UserMessage) {
                if (index == userMessageIndex) {
                    if (includeTarget) {
                        prefix.add(event);
                    }
                    return prefix;
                }
                index++;
            }
            prefix.add(event);
        }
        throw new ServiceException(404, "MESSAGE_NOT_FOUND", "消息不存在: " + userMessageIndex);
    }

    void copyEvents(String targetSessionId, List<SessionEvent> events) {
        for (SessionEvent event : events) {
            SessionEvent.Builder builder = SessionEvent.builder()
                .sessionId(targetSessionId)
                .type(event.getType())
                .timestamp(event.getTimestamp())
                .metadata(event.getMetadata());
            if (event.hasMessage()) {
                builder.message(event.getMessage());
            } else {
                builder.payload(event.getPayload());
            }
            sessions.appendEvent(builder.build());
        }
    }

    void rewind(String sessionId, int userMessageIndex) {
        Session source = require(sessionId);
        requireIdle(sessionId);
        List<SessionEvent> prefix = prefixEvents(sessionId, userMessageIndex, false);
        Map<String, Object> metadata = source.metadata() == null
            ? new LinkedHashMap<>(Map.of(SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE,
                SessionMetadata.TITLE, SessionMetadata.DEFAULT_TITLE))
            : new LinkedHashMap<>(source.metadata());
        sessions.delete(sessionId);
        repository.save(Session.builder()
            .id(sessionId)
            .createdAt(source.createdAt())
            .expiresAt(source.expiresAt())
            .metadata(metadata)
            .build());
        copyEvents(sessionId, prefix);
    }

    static String branchTitle(Session source) {
        return titleOf(source) + " · 分支";
    }

    static boolean isArchived(Session session) {
        return session.metadata() != null
            && Boolean.TRUE.equals(session.metadata().get(SessionMetadata.ARCHIVED));
    }

    static String titleOf(Session session) {
        if (session.metadata() == null) {
            return SessionMetadata.DEFAULT_TITLE;
        }
        Object title = session.metadata().get(SessionMetadata.TITLE);
        return title == null ? SessionMetadata.DEFAULT_TITLE : title.toString();
    }

    static void requireId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "sessionId 不能为空");
        }
    }

    static void validateTitle(String title) {
        if (!StringUtils.hasText(title)) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "title 不能为空");
        }
        if (title.trim().length() > MAX_TITLE_LENGTH) {
            throw new ServiceException(400, "INVALID_ARGUMENT",
                "title 长度不能超过 " + MAX_TITLE_LENGTH);
        }
    }
}
