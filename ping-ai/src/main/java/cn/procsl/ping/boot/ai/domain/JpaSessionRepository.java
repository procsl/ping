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
            createEntity(session);
        } else {
            updateEntity(entity, session);
        }
        return session;
    }

    @Override
    public boolean saveIfAbsent(org.springframework.ai.session.Session session) {
        Assert.notNull(session, "session must not be null");
        if (findEntity(session.id()) != null) {
            return false;
        }
        createEntity(session);
        entityManager.flush();
        return true;
    }

    private void createEntity(org.springframework.ai.session.Session session) {
        Session entity = newEntity(session);
        applySession(entity, session);
        entityManager.persist(entity);
    }

    private void updateEntity(Session entity, org.springframework.ai.session.Session session) {
        applySession(entity, session);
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
            .createQuery("select s from Session s where (s.expiresAt is null or s.expiresAt > :now) "
                + "order by s.createdAt asc, s.sessionId asc", Session.class)
            .setParameter("now", now)
            .getResultList();
        List<org.springframework.ai.session.Session> result = new ArrayList<>();
        for (Session entity : entities) {
            if (isExpired(entity, now)) {
                continue;
            }
            org.springframework.ai.session.Session session = toSession(entity);
            if (matchesMetadata(session, key, value)) {
                result.add(session);
            }
        }
        return result;
    }

    private static boolean matchesMetadata(org.springframework.ai.session.Session session,
                                           String key, String value) {
        Object actual = session.metadata().get(key);
        return actual != null && value.equals(String.valueOf(actual));
    }

    @Override
    public void delete(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Session entity = findEntity(sessionId);
        if (entity == null) {
            return;
        }
        deleteEvents(entity.getSessionId());
        entityManager.remove(entity);
        entityManager.flush();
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
        deleteEvents(expiredIds);
        expired.forEach(entityManager::remove);
        return expired.size();
    }

    private void deleteEvents(String sessionId) {
        entityManager.createQuery("delete from SessionEvent e where e.sessionId = :sessionId")
            .setParameter("sessionId", sessionId)
            .executeUpdate();
    }

    private void deleteEvents(List<String> sessionIds) {
        entityManager.createQuery("delete from SessionEvent e where e.sessionId in :ids")
            .setParameter("ids", sessionIds)
            .executeUpdate();
    }

    @Override
    public void appendEvent(org.springframework.ai.session.SessionEvent event) {
        Assert.notNull(event, "event must not be null");
        Assert.hasText(event.getSessionId(), "event.sessionId must not be null or empty");
        Session session = findEntityForUpdate(event.getSessionId());
        if (session == null) {
            throw new IllegalArgumentException("Session not found: " + event.getSessionId());
        }
        if (eventExists(event.getId())) {
            return;
        }
        long nextSeq = nextSeq(event.getSessionId());
        persistEvent(event, nextSeq);
        session.setEventVersion(session.getEventVersion() + 1);
    }

    private boolean eventExists(String eventId) {
        Long count = entityManager.createQuery(
                "select count(e) from SessionEvent e where e.id = :id", Long.class)
            .setParameter("id", eventId)
            .getSingleResult();
        return count != null && count > 0;
    }

    @Override
    public boolean appendEvents(String sessionId, List<org.springframework.ai.session.SessionEvent> events, long expectedVersion) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Assert.notEmpty(events, "events must not be empty");

        Session session = findEntityForUpdate(sessionId);
        if (session == null) {
            throw new IllegalArgumentException("Session not found: " + sessionId);
        }
        for (org.springframework.ai.session.SessionEvent event : events) {
            Assert.isTrue(sessionId.equals(event.getSessionId()),
                () -> "Session event " + event.getId() + " has mismatched sessionId: " + event.getSessionId());
        }
        if (session.getEventVersion() != expectedVersion) {
            return false;
        }
        List<String> candidateIds = events.stream().map(org.springframework.ai.session.SessionEvent::getId).distinct().toList();
        List<String> existing = candidateIds.isEmpty() ? List.of() : entityManager.createQuery(
                "select e.id from SessionEvent e where e.sessionId = :sessionId and e.id in :ids", String.class)
            .setParameter("sessionId", sessionId)
            .setParameter("ids", candidateIds)
            .getResultList();
        Set<String> existingIds = new HashSet<>(existing);
        validateEvents(sessionId, events, existingIds);
        long seq = nextSeq(sessionId);
        for (org.springframework.ai.session.SessionEvent event : events) {
            persistEvent(event, seq++);
        }
        session.setEventVersion(session.getEventVersion() + 1);
        return true;
    }

    private static void validateEvents(String sessionId,
                                       List<org.springframework.ai.session.SessionEvent> events,
                                       Set<String> existingIds) {
        for (org.springframework.ai.session.SessionEvent event : events) {
            validateEvent(sessionId, event, existingIds);
        }
    }

    private static void validateEvent(String sessionId,
                                      org.springframework.ai.session.SessionEvent event,
                                      Set<String> existingIds) {
        Assert.isTrue(sessionId.equals(event.getSessionId()),
            () -> "Session event " + event.getId() + " has mismatched sessionId: " + event.getSessionId());
        Assert.isTrue(existingIds.add(event.getId()),
            () -> "Duplicate session event id: " + event.getId() + " for session " + sessionId);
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
        if (!filter.activeView() && filter.eventTypes() != null && !filter.eventTypes().isEmpty()) {
            return findByEventTypes(sessionId, filter);
        }
        List<org.springframework.ai.session.SessionEvent> events = loadEvents(sessionId);
        return filter.apply(events);
    }

    private List<org.springframework.ai.session.SessionEvent> findByEventTypes(String sessionId, EventFilter filter) {
        Set<EventType> types = filter.eventTypes();
        Set<String> names = new HashSet<>();
        for (EventType type : types) names.add(type.name());
        boolean pushLimit = filter.messageTypes() == null && !filter.excludeSynthetic()
            && filter.window() instanceof EventFilter.Window.Last
            && types.stream().noneMatch(type -> EventType.MESSAGE.equals(type));
        String jpql = "select e from SessionEvent e where e.sessionId = :sessionId "
            + "and (e.eventType in :types or e.eventType is null) order by e.seq "
            + (pushLimit ? "desc" : "asc");
        jakarta.persistence.TypedQuery<SessionEvent> query = entityManager.createQuery(jpql, SessionEvent.class)
            .setParameter("sessionId", sessionId)
            .setParameter("types", names);
        if (pushLimit) {
            query.setMaxResults(((EventFilter.Window.Last) filter.window()).n());
        }
        List<SessionEvent> entities = query.getResultList();
        List<org.springframework.ai.session.SessionEvent> events = new ArrayList<>(entities.size());
        for (SessionEvent entity : entities) {
            events.add(readEvent(entity.getEventJson()));
        }
        if (pushLimit) java.util.Collections.reverse(events);
        return filter.apply(events);
    }

    public record SeqEvent(long seq, org.springframework.ai.session.SessionEvent event) {
    }

    @Transactional(readOnly = true)
    public List<SeqEvent> findAfter(String sessionId, long afterSeq, int limit) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        List<SessionEvent> rows = entityManager.createQuery(
                "select e from SessionEvent e where e.sessionId = :sessionId and e.seq > :afterSeq order by e.seq asc",
                SessionEvent.class)
            .setParameter("sessionId", sessionId)
            .setParameter("afterSeq", afterSeq)
            .setMaxResults(limit)
            .getResultList();
        List<SeqEvent> result = new ArrayList<>(rows.size());
        for (SessionEvent row : rows) {
            result.add(new SeqEvent(row.getSeq(), readEvent(row.getEventJson())));
        }
        return result;
    }

    @Transactional(readOnly = true)
    public List<SeqEvent> findBefore(String sessionId, Long beforeSeq, int limit) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        String jpql = "select e from SessionEvent e where e.sessionId = :sessionId"
            + (beforeSeq != null ? " and e.seq < :beforeSeq" : "") + " order by e.seq desc";
        jakarta.persistence.TypedQuery<SessionEvent> query = entityManager.createQuery(jpql, SessionEvent.class)
            .setParameter("sessionId", sessionId)
            .setMaxResults(limit);
        if (beforeSeq != null) query.setParameter("beforeSeq", beforeSeq);
        List<SessionEvent> rows = query.getResultList();
        List<SeqEvent> result = new ArrayList<>(rows.size());
        for (SessionEvent row : rows) {
            result.add(new SeqEvent(row.getSeq(), readEvent(row.getEventJson())));
        }
        java.util.Collections.reverse(result);
        return result;
    }

    @Transactional(readOnly = true)
    public long maxSeq(String sessionId) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Long max = entityManager.createQuery(
                "select max(e.seq) from SessionEvent e where e.sessionId = :sessionId", Long.class)
            .setParameter("sessionId", sessionId)
            .getSingleResult();
        return max == null ? 0L : max;
    }

    public int backfillEventTypes() {
        int total = 0;
        while (true) {
            List<SessionEvent> batch = entityManager.createQuery(
                    "select e from SessionEvent e where e.eventType is null order by e.id asc", SessionEvent.class)
                .setMaxResults(200)
                .getResultList();
            if (batch.isEmpty()) break;
            for (SessionEvent row : batch) {
                Object type = readMetadata(row.getEventJson()).get("type");
                if (type != null) row.setEventType(type.toString());
            }
            entityManager.flush();
            total += batch.size();
            if (batch.size() < 200) break;
        }
        return total;
    }

    @Override
    @Transactional(readOnly = true)
    public List<org.springframework.ai.session.SessionEvent> searchEvents(String sessionId, EventQuery query) {
        Assert.hasText(sessionId, "sessionId must not be null or empty");
        Assert.notNull(query, "query must not be null");
        return SessionRepository.super.searchEvents(sessionId, query);
    }

    private Session newEntity(org.springframework.ai.session.Session session) {
        Session entity = new Session();
        entity.setSessionId(session.id());
        entity.setEventVersion(0L);
        return entity;
    }

    private Session findEntity(String sessionId) {
        return entityManager.find(Session.class, sessionId);
    }

    private Session findEntityForUpdate(String sessionId) {
        return entityManager.find(Session.class, sessionId, LockModeType.PESSIMISTIC_WRITE);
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
        List<SessionEvent> entities = entityManager.createQuery(
                "select e from SessionEvent e where e.sessionId = :sessionId order by e.seq asc",
                SessionEvent.class)
            .setParameter("sessionId", sessionId)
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
        entity.setSessionId(event.getSessionId());
        entity.setSeq(seq);
        entity.setEventType(event.getType().name());
        SessionEventCodec.EncodedEvent encoded = eventCodec.encode(event);
        entity.setEventJson(writeJson(new StoredEvent(
            event.getId(), event.getSessionId(), event.getTimestamp(),
            encoded.type(), encoded.messageType(), encoded.text(), encoded.payload(),
            event.getMetadata())));
        entityManager.persist(entity);
    }

    private long nextSeq(String sessionId) {
        Long max = entityManager.createQuery(
                "select max(e.seq) from SessionEvent e where e.sessionId = :sessionId", Long.class)
            .setParameter("sessionId", sessionId)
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
