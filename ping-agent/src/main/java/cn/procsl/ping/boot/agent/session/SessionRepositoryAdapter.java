package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.domain.SessionMetadata;
import cn.procsl.ping.boot.agent.session.domain.StoredSessionEvent;
import cn.procsl.ping.boot.agent.session.repository.SessionMetadataLockRepository;
import org.jspecify.annotations.NonNull;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.support.SessionEventCodec;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

final class SessionRepositoryAdapter implements SessionRepository {

    private static final Sort METADATA_ORDER = Sort.by(Sort.Direction.ASC, "createdAt").and(Sort.by(Sort.Direction.ASC, "sessionId"));
    private static final Sort EVENT_ORDER = Sort.by(Sort.Direction.ASC, "seq");
    private static final Sort LAST_SEQ = Sort.by(Sort.Direction.DESC, "seq");

    private final JpaRepository<SessionMetadata, String> metadataJpa;
    private final SessionMetadataLockRepository metadataLocks;
    private final JpaRepository<StoredSessionEvent, String> eventJpa;
    private final JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa;
    private final SessionEventCodec codec;
    private final TransactionTemplate transactions;
    private volatile Consumer<SessionCommittedEvent> committedConsumer = event -> {
    };

    SessionRepositoryAdapter(JpaRepository<SessionMetadata, String> metadataJpa,
                             SessionMetadataLockRepository metadataLocks,
                             JpaRepository<StoredSessionEvent, String> eventJpa,
                             JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa,
                             JsonMapper json,
                             PlatformTransactionManager transactionManager) {
        this.metadataJpa = metadataJpa;
        this.metadataLocks = metadataLocks;
        this.eventJpa = eventJpa;
        this.eventSpecJpa = eventSpecJpa;
        this.codec = new SessionEventCodec(json);
        this.transactions = new TransactionTemplate(transactionManager);
    }

    void setCommittedConsumer(Consumer<SessionCommittedEvent> consumer) {
        this.committedConsumer = Objects.requireNonNull(consumer, "consumer 不能为空");
    }

    @Override
    public Session save(@NonNull Session session) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                this.transactions.executeWithoutResult(status -> {
                    SessionMetadata metadata = this.metadataLocks.findBySessionId(session.id()).orElseGet(SessionMetadata::new);
                    metadata.update(session, this.codec);
                    this.metadataJpa.save(metadata);
                    this.metadataJpa.flush();
                });
                return session;
            } catch (DataIntegrityViolationException ex) {
                if (attempt == 1 || !this.metadataJpa.existsById(session.id())) {
                    throw ex;
                }
            }
        }
        return session;
    }

    @Override
    public boolean saveIfAbsent(@NonNull Session session) {
        try {
            Boolean saved = this.transactions.execute(status -> {
                if (this.metadataJpa.existsById(session.id())) {
                    return false;
                }
                SessionMetadata metadata = new SessionMetadata();
                metadata.update(session, this.codec);
                this.metadataJpa.save(metadata);
                this.metadataJpa.flush();
                return true;
            });
            return Boolean.TRUE.equals(saved);
        } catch (DataIntegrityViolationException ex) {
            if (this.metadataJpa.existsById(session.id())) {
                return false;
            }
            throw ex;
        }
    }

    @Override
    public Session findById(@NonNull String sessionId) {
        SessionMetadata metadata = this.metadataJpa.findById(sessionId).orElse(null);
        if (metadata == null || metadata.isExpired(Instant.now())) {
            return null;
        }
        return metadata.toSession(this.codec);
    }

    @Override
    public List<Session> findByMetadata(@NonNull String name, @NonNull String value) {
        Instant now = Instant.now();
        return this.metadataJpa.findAll(METADATA_ORDER).stream()
            .filter(metadata -> !metadata.isExpired(now))
            .filter(metadata -> metadata.hasMetadata(name, value, this.codec))
            .map(m -> m.toSession(this.codec))
            .toList();
    }

    @Override
    public void delete(@NonNull String sessionId) {
        this.transactions.executeWithoutResult(status -> {
            SessionMetadata locked = this.metadataLocks.findBySessionId(sessionId).orElse(null);
            List<StoredSessionEvent> events = this.findRows(sessionId);
            if (!events.isEmpty()) {
                this.eventJpa.deleteAllInBatch(events);
            }
            if (locked != null) {
                this.metadataJpa.delete(locked);
            }
            this.metadataJpa.flush();
        });
    }

    @Override
    public int deleteExpiredSessions(Instant before) {
        List<String> candidates = this.metadataJpa.findAll(METADATA_ORDER).stream()
            .filter(metadata -> metadata.isExpired(before))
            .map(SessionMetadata::getSessionId)
            .toList();
        int count = 0;
        for (String sessionId : candidates) {
            Boolean removed = this.transactions.execute(status -> {
                SessionMetadata locked = this.metadataLocks.findBySessionId(sessionId).orElse(null);
                if (locked == null || !locked.isExpired(before)) {
                    return false;
                }
                List<StoredSessionEvent> events = this.findRows(sessionId);
                if (!events.isEmpty()) {
                    this.eventJpa.deleteAllInBatch(events);
                }
                this.metadataJpa.delete(locked);
                this.metadataJpa.flush();
                return true;
            });
            if (Boolean.TRUE.equals(removed)) {
                count++;
            }
        }
        return count;
    }

    @Override
    public void appendEvent(@NonNull SessionEvent event) {
        String sessionId = event.getSessionId();
        try {
            StoredSessionEvent written = this.transactions.execute(status -> {
                SessionMetadata metadata = lockMetadata(sessionId);
                StoredSessionEvent existing = this.eventJpa.findById(event.getId()).orElse(null);
                if (existing != null) {
                    existing.checkSessionMatch(sessionId);
                    return null;
                }
                long seq = this.nextSeq(sessionId);
                StoredSessionEvent row = StoredSessionEvent.of(event, seq, this.codec);
                this.eventJpa.save(row);
                metadata.advanceVersion();
                this.metadataJpa.flush();
                return row;
            });
            if (written != null) {
                this.publish(written);
            }
        } catch (DataIntegrityViolationException ex) {
            StoredSessionEvent winner = this.eventJpa.findById(event.getId()).orElse(null);
            if (winner != null) {
                winner.checkSessionMatch(sessionId);
                return;
            }
            throw ex;
        }
    }

    @Override
    public boolean appendEvents(@NonNull String sessionId, @NonNull List<SessionEvent> events, long expectedVersion) {
        StoredSessionEvent.validateBatch(sessionId, events);
        List<StoredSessionEvent> written = this.transactions.execute(status -> {
            SessionMetadata metadata = lockMetadata(sessionId);
            if (!metadata.matchesVersion(expectedVersion)) {
                return null;
            }
            List<StoredSessionEvent> existing = this.eventJpa.findAllById(events.stream().map(SessionEvent::getId).toList());
            StoredSessionEvent.ensureAllNew(existing);
            long seq = this.nextSeq(sessionId);
            List<StoredSessionEvent> rows = new ArrayList<>(events.size());
            for (SessionEvent event : events) {
                rows.add(StoredSessionEvent.of(event, seq++, this.codec));
            }
            this.eventJpa.saveAll(rows);
            metadata.advanceVersion();
            this.metadataJpa.flush();
            return rows;
        });
        if (written == null) {
            return false;
        }
        written.forEach(this::publish);
        return true;
    }

    @Override
    public long getEventVersion(@NonNull String sessionId) {
        return this.metadataJpa.findById(sessionId).map(SessionMetadata::getEventVersion).orElse(0L);
    }

    @Override
    public List<SessionEvent> findEvents(@NonNull String sessionId, EventFilter filter) {
        List<SessionEvent> events = this.findRows(sessionId).stream().map(row -> row.toEvent(this.codec)).toList();
        return filter.apply(events);
    }

    List<StoredSessionEvent> findRows(String sessionId) {
        Specification<StoredSessionEvent> spec = (root, query, cb) -> cb.equal(root.get("sessionId"), sessionId);
        return this.eventSpecJpa.findAll(spec, EVENT_ORDER);
    }

    List<StoredSessionEvent> findRowsAfter(String sessionId, long afterSeq, int limit) {
        Specification<StoredSessionEvent> spec = (root, query, cb) -> cb.and(
            cb.equal(root.get("sessionId"), sessionId),
            cb.greaterThan(root.get("seq"), afterSeq));
        return this.eventSpecJpa.findAll(spec, PageRequest.of(0, limit, EVENT_ORDER)).getContent();
    }

    SessionEvent toEvent(StoredSessionEvent row) {
        return row.toEvent(this.codec);
    }

    private void publish(StoredSessionEvent row) {
        this.committedConsumer.accept(new SessionCommittedEvent(
            row.getSessionId(), row.getSeq(), row.getId(), row.toEvent(this.codec)));
    }

    private SessionMetadata lockMetadata(String sessionId) {
        return this.metadataLocks.findBySessionId(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("Session not found: " + sessionId));
    }

    private long nextSeq(String sessionId) {
        Specification<StoredSessionEvent> spec = (root, query, cb) -> cb.equal(root.get("sessionId"), sessionId);
        List<StoredSessionEvent> top = this.eventSpecJpa.findAll(spec,
            PageRequest.of(0, 1, LAST_SEQ)).getContent();
        return top.isEmpty() ? 1L : top.getFirst().getSeq() + 1L;
    }
}
