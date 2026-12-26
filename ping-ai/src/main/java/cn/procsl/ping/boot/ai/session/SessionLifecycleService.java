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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

@Service
public class SessionLifecycleService {

    private static final int MAX_SESSION_TITLE_LENGTH = 200;
    private static final Set<EventType> TIMELINE_TYPES = Set.of(
        EventType.MESSAGE, EventType.of("PING.AI.ERROR"), EventType.of("PING.AI.USAGE"));

    private final org.springframework.ai.session.SessionService sessions;
    private final SessionRepository sessionRepository;
    private final TurnService turns;

    public SessionLifecycleService(org.springframework.ai.session.SessionService sessions,
                          SessionRepository sessionRepository,
                          TurnService turns) {
        this.sessions = Objects.requireNonNull(sessions, "sessionService 不能为空");
        this.sessionRepository = sessionRepository;
        this.turns = Objects.requireNonNull(turns, "turnService 不能为空");
    }

    public Session createRaw(String title, Boolean archived) {
        String sessionTitle = title == null || title.isBlank()
            ? SessionMetadata.DEFAULT_TITLE : title.trim();
        Map<String, Object> metadata = new LinkedHashMap<>();
        metadata.put(SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE);
        metadata.put(SessionMetadata.TITLE, sessionTitle);
        if (Boolean.TRUE.equals(archived)) {
            metadata.put(SessionMetadata.ARCHIVED, true);
        }
        return sessions.create(CreateSessionRequest.builder()
            .metadata(metadata)
            .build());
    }

    public Session findSession(String sessionId) {
        return requireSession(sessionId);
    }

    public Session requireSession(String sessionId) {
        requireSessionId(sessionId);
        Session session = sessions.findById(sessionId);
        if (session == null) {
            throw new ServiceException(404, "SESSION_NOT_FOUND", "会话不存在: " + sessionId);
        }
        return session;
    }

    public static void requireSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "sessionId 不能为空");
        }
    }

    public Page findAgentSessions(int offset, int limit) {
        List<Session> all = allAgentSessionsSorted();
        int start = Math.min(Math.max(offset, 0), all.size());
        int end = Math.min(start + Math.max(limit, 1), all.size());
        return new Page(all.size(), all.subList(start, end));
    }

    public Session findLatestAgentSession(boolean includeArchived) {
        for (Session session : allAgentSessionsSorted()) {
            if (includeArchived || !isArchived(session)) {
                return session;
            }
        }
        return null;
    }

    public static boolean isArchived(Session session) {
        return session.metadata() != null
            && Boolean.TRUE.equals(session.metadata().get(SessionMetadata.ARCHIVED));
    }

    private List<Session> allAgentSessionsSorted() {
        return sessions.findByMetadata(SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE).stream()
            .sorted(Comparator.comparing(Session::createdAt).reversed())
            .toList();
    }

    public Session updateMetadata(String sessionId, String title, Boolean archived) {
        Session session = requireSession(sessionId);
        if (title != null) {
            validateSessionTitle(title);
        }
        if (title == null && archived == null) {
            return session;
        }
        if (sessionRepository == null) {
            throw new IllegalStateException("sessionRepository 不能为空");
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
        return sessionRepository.save(Session.builder()
            .id(session.id())
            .createdAt(session.createdAt())
            .expiresAt(session.expiresAt())
            .metadata(metadata)
            .build());
    }

    public static void validateSessionTitle(String title) {
        if (!StringUtils.hasText(title)) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "title 不能为空");
        }
        if (title.trim().length() > MAX_SESSION_TITLE_LENGTH) {
            throw new ServiceException(400, "INVALID_ARGUMENT",
                "title 长度不能超过 " + MAX_SESSION_TITLE_LENGTH);
        }
    }

    public Session generateTitle(String sessionId) {
        Session session = requireSession(sessionId);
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

    public void delete(String sessionId) {
        requireSession(sessionId);
        requireSessionIdle(sessionId);
        sessions.delete(sessionId);
    }

    public void requireSessionIdle(String sessionId) {
        TurnStatus status = turns.status(sessionId);
        if (status.isRunning() || status.isParked()) {
            throw new ServiceException(409, "SESSION_BUSY",
                "会话正在运行或等待审批，无法操作: " + sessionId);
        }
    }

    public List<SessionEvent> timelineEvents(String sessionId) {
        EventFilter filter = EventFilter.builder()
            .activeView(true)
            .eventTypes(TIMELINE_TYPES)
            .build();
        return sessions.getEvents(sessionId, filter);
    }

    public List<SessionEvent> prefixEvents(String sessionId, int userMessageIndex,
                                           boolean includeTarget) {
        if (userMessageIndex < 0) {
            throw new ServiceException(400, "INVALID_ARGUMENT",
                "userMessageIndex 不能小于 0");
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
        throw new ServiceException(404, "MESSAGE_NOT_FOUND",
            "消息不存在: " + userMessageIndex);
    }

    public void copyEvents(String targetSessionId, List<SessionEvent> events) {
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

    @Transactional
    public void rewind(String sessionId, int userMessageIndex) {
        Session source = requireSession(sessionId);
        requireSessionIdle(sessionId);
        List<SessionEvent> prefix = prefixEvents(sessionId, userMessageIndex, false);
        Map<String, Object> metadata = source.metadata() == null
            ? new LinkedHashMap<>(Map.of(
                SessionMetadata.AGENT, SessionMetadata.AGENT_VALUE,
                SessionMetadata.TITLE, SessionMetadata.DEFAULT_TITLE))
            : new LinkedHashMap<>(source.metadata());
        sessions.delete(sessionId);
        if (sessionRepository != null) {
            sessionRepository.save(Session.builder()
                .id(sessionId)
                .createdAt(source.createdAt())
                .expiresAt(source.expiresAt())
                .metadata(metadata)
                .build());
        } else {
            sessions.create(CreateSessionRequest.builder()
                .id(sessionId)
                .metadata(metadata)
                .build());
        }
        copyEvents(sessionId, prefix);
    }

    public static String branchTitle(Session source) {
        String title = source.metadata() == null
            ? null : Objects.toString(source.metadata().get(SessionMetadata.TITLE), null);
        return (title == null || title.isBlank() ? SessionMetadata.DEFAULT_TITLE : title) + " · 分支";
    }
}
