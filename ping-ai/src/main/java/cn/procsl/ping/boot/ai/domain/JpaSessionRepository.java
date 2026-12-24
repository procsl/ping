package cn.procsl.ping.boot.ai.domain;

import jakarta.persistence.EntityManager;
import jakarta.persistence.LockModeType;
import jakarta.persistence.PersistenceContext;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventQuery;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.support.SessionEventCodec;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.Assert;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 基于 JPA 的 SessionRepository，实现语义对齐 {@code InMemorySessionRepository}。
 *
 * <p>会话与事件分别落表；事件以 JSON 完整保真存储，版本号用于 appendEvents 的乐观并发控制。</p>
 */
@Repository
@Transactional
public class JpaSessionRepository implements SessionRepository {

    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {
    };

    @PersistenceContext
    private EntityManager entityManager;

    private final JsonMapper json;
    private final SessionEventCodec eventCodec;

    public JpaSessionRepository(JsonMapper json) {
        this.json = json;
        this.eventCodec = new SessionEventCodec(json);
    }

    @Override
    public org.springframework.ai.session.Session save(org.springframework.ai.session.Session session) {
        Assert.notNull(session, "session must not be null");
        Session entity = findEntity(session.id());
        if (entity == null) {
            entity = newEntity(session);
            applySession(entity, session);
            entityManager.persist(entity);
        } else {
            // 对齐内存实现：保存会话信息时保留既有事件与版本号。
            applySession(entity, session);
            entityManager.merge(entity);
        }
        return session;
    }

    @Override
    public boolean saveIfAbsent(org.springframework.ai.session.Session session) {
        Assert.notNull(session, "session must not be null");
        Session existing = findEntity(session.id());
        if (existing != null) {
            return false;
        }
        Session entity = newEntity(session);
        applySession(entity, session);
        entityManager.persist(entity);
        entityManager.flush();
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public org.springframework.ai.session.Session findById(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Session entity = findEntity(sessionId);
        if (entity == null || isExpired(entity, Instant.now())) {
            return null;
        }
        return toSession(entity);
    }

    @Override
    @Transactional(readOnly = true)
    public List<org.springframework.ai.session.Session> findByMetadata(String key, String value) {
        Assert.hasText(key, "key must not be null or empty");
        Assert.notNull(value, "value must not be null");
        Instant now = Instant.now();
        List<Session> entities = entityManager
            .createQuery("select s from Session s", Session.class)
            .getResultList();
        List<org.springframework.ai.session.Session> result = new ArrayList<>();
        for (Session entity : entities) {
            if (isExpired(entity, now)) {
                continue;
            }
            org.springframework.ai.session.Session session = toSession(entity);
            Object actual = session.metadata().get(key);
            if (value.equals(actual)) {
                result.add(session);
            }
        }
        return result;
    }

    @Override
    public void delete(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Session entity = findEntity(sessionId);
        if (entity == null) {
            return;
        }
        entityManager.createQuery("delete from SessionEvent e where e.sessionId = :sessionId")
            .setParameter("sessionId", sessionId)
            .executeUpdate();
        entityManager.remove(entity);
    }

    @Override
    public int deleteExpiredSessions(Instant now) {
        Assert.notNull(now, "now must not be null");
        List<Session> expired = entityManager.createQuery(
                "select s from Session s where s.expiresAt is not null and s.expiresAt <= :now",
                Session.class)
            .setParameter("now", now)
            .getResultList();
        if (expired.isEmpty()) {
            return 0;
        }
        List<String> expiredIds = expired.stream().map(Session::getSessionId).toList();
        entityManager.createQuery("delete from SessionEvent e where e.sessionId in :ids")
            .setParameter("ids", expiredIds)
            .executeUpdate();
        for (Session entity : expired) {
            entityManager.remove(entity);
        }
        return expired.size();
    }

    @Override
    public void appendEvent(org.springframework.ai.session.SessionEvent event) {
        Assert.notNull(event, "event must not be null");
        Assert.hasText(event.getSessionId(), "event.sessionId must not be null or empty");
        Session session = findEntityForUpdate(event.getSessionId());
        if (session == null) {
            throw new IllegalArgumentException("Session not found: " + event.getSessionId());
        }

        Long count = entityManager.createQuery(
                "select count(e) from SessionEvent e where e.id = :id", Long.class)
            .setParameter("id", event.getId())
            .getSingleResult();
        if (count != null && count > 0) {
            return;
        }

        long nextSeq = nextSeq(event.getSessionId());
        persistEvent(event, nextSeq);
        session.setEventVersion(session.getEventVersion() + 1);
        entityManager.merge(session);
    }

    @Override
    public boolean appendEvents(String sessionId, List<org.springframework.ai.session.SessionEvent> events, long expectedVersion) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Assert.notEmpty(events, "events must not be empty");

        Session session = requireSession(sessionId);
        Set<String> existingIds = new HashSet<>(entityManager.createQuery(
                "select e.id from SessionEvent e where e.sessionId = :sessionId", String.class)
            .setParameter("sessionId", sessionId)
            .getResultList());

        for (org.springframework.ai.session.SessionEvent event : events) {
            Assert.isTrue(sessionId.equals(event.getSessionId()),
                () -> "Session event " + event.getId() + " has mismatched sessionId: " + event.getSessionId());
            Assert.isTrue(existingIds.add(event.getId()),
                () -> "Duplicate session event id: " + event.getId() + " for session " + sessionId);
        }

        int claimed = entityManager.createQuery(
                "update Session s set s.eventVersion = s.eventVersion + 1 "
                    + "where s.id = :id and s.eventVersion = :expectedVersion")
            .setParameter("id", session.getId())
            .setParameter("expectedVersion", expectedVersion)
            .executeUpdate();
        if (claimed != 1) {
            return false;
        }

        long seq = nextSeq(sessionId);
        for (org.springframework.ai.session.SessionEvent event : events) {
            persistEvent(event, seq++);
        }
        return true;
    }

    @Override
    @Transactional(readOnly = true)
    public long getEventVersion(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Session session = findEntity(sessionId);
        return session == null ? 0L : session.getEventVersion();
    }

    @Override
    @Transactional(readOnly = true)
    public List<org.springframework.ai.session.SessionEvent> findEvents(String sessionId, EventFilter filter) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Assert.notNull(filter, "filter must not be null");
        List<org.springframework.ai.session.SessionEvent> events = loadEvents(sessionId);
        return filter.apply(events);
    }

    @Override
    @Transactional(readOnly = true)
    public List<org.springframework.ai.session.SessionEvent> searchEvents(String sessionId, EventQuery query) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Assert.notNull(query, "query must not be null");
        return SessionRepository.super.searchEvents(sessionId, query);
    }

    private Session requireSession(String sessionId) {
        Session session = findEntity(sessionId);
        if (session == null) {
            throw new IllegalArgumentException("Session not found: " + sessionId);
        }
        return session;
    }

    private Session newEntity(org.springframework.ai.session.Session session) {
        Session entity = new Session();
        entity.assignId(parseSessionId(session.id()));
        entity.setEventVersion(0L);
        return entity;
    }

    private Session findEntity(String sessionId) {
        Long id = parseSessionId(sessionId);
        return entityManager.find(Session.class, id);
    }

    private Session findEntityForUpdate(String sessionId) {
        Long id = parseSessionId(sessionId);
        return entityManager.find(Session.class, id, LockModeType.PESSIMISTIC_WRITE);
    }

    private static Long parseSessionId(String sessionId) {
        try {
            return Long.valueOf(sessionId);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("非法 sessionId（应为数字字符串）: " + sessionId, ex);
        }
    }

    private void applySession(Session entity, org.springframework.ai.session.Session session) {
        entity.setCreatedAt(session.createdAt());
        entity.setExpiresAt(session.expiresAt());
        entity.setMetadataJson(writeJson(session.metadata() == null ? Map.of() : session.metadata()));
    }

    private org.springframework.ai.session.Session toSession(Session entity) {
        Map<String, Object> metadata = readMetadata(entity.getMetadataJson());
        return org.springframework.ai.session.Session.builder()
            .id(entity.getSessionId())
            .createdAt(entity.getCreatedAt())
            .expiresAt(entity.getExpiresAt())
            .metadata(metadata)
            .build();
    }

    private List<org.springframework.ai.session.SessionEvent> loadEvents(String sessionId) {
        String normalizedSessionId = String.valueOf(parseSessionId(sessionId));
        List<SessionEvent> entities = entityManager.createQuery(
                "select e from SessionEvent e where e.sessionId = :sessionId order by e.seq asc",
                SessionEvent.class)
            .setParameter("sessionId", normalizedSessionId)
            .getResultList();
        List<org.springframework.ai.session.SessionEvent> events = new ArrayList<>(entities.size());
        for (SessionEvent entity : entities) {
            events.add(readEvent(entity.getEventJson()));
        }
        return events;
    }

    private void persistEvent(org.springframework.ai.session.SessionEvent event, long seq) {
        SessionEvent entity = new SessionEvent();
        entity.setId(event.getId());
        entity.setSessionId(String.valueOf(parseSessionId(event.getSessionId())));
        entity.setSeq(seq);
        SessionEventCodec.EncodedEvent encoded = eventCodec.encode(event);
        entity.setEventJson(writeJson(new StoredEvent(
            event.getId(), event.getSessionId(), event.getTimestamp(),
            encoded.type(), encoded.messageType(), encoded.text(), encoded.payload(),
            event.getMetadata())));
        entityManager.persist(entity);
    }

    private long nextSeq(String sessionId) {
        String normalizedSessionId = String.valueOf(parseSessionId(sessionId));
        Long max = entityManager.createQuery(
                "select max(e.seq) from SessionEvent e where e.sessionId = :sessionId", Long.class)
            .setParameter("sessionId", normalizedSessionId)
            .getSingleResult();
        return (max == null ? 0L : max) + 1L;
    }

    private static boolean isExpired(Session entity, Instant now) {
        return entity.getExpiresAt() != null && !entity.getExpiresAt().isAfter(now);
    }

    private String writeJson(Object value) {
        return json.writeValueAsString(value);
    }

    private Map<String, Object> readMetadata(String raw) {
        if (raw == null || raw.isBlank()) {
            return new LinkedHashMap<>();
        }
        Map<String, Object> value = json.readValue(raw, MAP_TYPE);
        return value == null ? new LinkedHashMap<>() : new LinkedHashMap<>(value);
    }

    private org.springframework.ai.session.SessionEvent readEvent(String raw) {
        StoredEvent stored = json.readValue(raw, StoredEvent.class);
        SessionEventCodec.EncodedEvent encoded = new SessionEventCodec.EncodedEvent(
            stored.type(), stored.messageType(), stored.text(), stored.payload());
        return eventCodec.decode(encoded)
            .id(stored.id())
            .sessionId(stored.sessionId())
            .timestamp(stored.timestamp())
            .metadata(stored.metadata())
            .build();
    }

    private record StoredEvent(
        String id,
        String sessionId,
        Instant timestamp,
        EventType type,
        MessageType messageType,
        String text,
        String payload,
        Map<String, Object> metadata
    ) {
    }
}
