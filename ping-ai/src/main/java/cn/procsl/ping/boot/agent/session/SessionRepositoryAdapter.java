package cn.procsl.ping.boot.agent.session;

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

final class SessionRepositoryAdapter implements SessionRepository {

    private static final Sort MATE_ORDER = Sort.by(Sort.Direction.ASC, "createdAt").and(Sort.by(Sort.Direction.ASC, "sessionId"));
    private static final Sort EVENT_ORDER = Sort.by(Sort.Direction.ASC, "seq");
    private static final Sort LAST_SEQ = Sort.by(Sort.Direction.DESC, "seq");

    private final JpaRepository<HistoryMate, String> mateJpa;
    private final HistoryMateLockRepository mateLocks;
    private final JpaRepository<HistoryEvent, String> eventJpa;
    private final JpaSpecificationExecutor<HistoryEvent> eventSpecJpa;
    private final SessionEventCodec codec;
    private final TransactionTemplate transactions;

    SessionRepositoryAdapter(JpaRepository<HistoryMate, String> mateJpa,
                             HistoryMateLockRepository mateLocks,
                             JpaRepository<HistoryEvent, String> eventJpa,
                             JpaSpecificationExecutor<HistoryEvent> eventSpecJpa,
                             JsonMapper json,
                             PlatformTransactionManager transactionManager) {
        this.mateJpa = mateJpa;
        this.mateLocks = mateLocks;
        this.eventJpa = eventJpa;
        this.eventSpecJpa = eventSpecJpa;
        this.codec = new SessionEventCodec(json);
        this.transactions = new TransactionTemplate(transactionManager);
    }

    @Override
    public Session save(@NonNull Session session) {
        for (int attempt = 0; attempt < 2; attempt++) {
            try {
                this.transactions.executeWithoutResult(status -> {
                    HistoryMate mate = this.mateLocks.findBySessionId(session.id()).orElseGet(HistoryMate::new);
                    mate.update(session, this.codec);
                    this.mateJpa.save(mate);
                    this.mateJpa.flush();
                });
                return session;
            } catch (DataIntegrityViolationException ex) {
                if (attempt == 1 || !this.mateJpa.existsById(session.id())) {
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
                if (this.mateJpa.existsById(session.id())) {
                    return false;
                }
                HistoryMate mate = new HistoryMate();
                mate.update(session, this.codec);
                this.mateJpa.save(mate);
                this.mateJpa.flush();
                return true;
            });
            return Boolean.TRUE.equals(saved);
        } catch (DataIntegrityViolationException ex) {
            if (this.mateJpa.existsById(session.id())) {
                return false;
            }
            throw ex;
        }
    }

    @Override
    public Session findById(@NonNull String sessionId) {
        HistoryMate mate = this.mateJpa.findById(sessionId).orElse(null);
        if (mate == null || mate.isExpired(Instant.now())) {
            return null;
        }
        return mate.toSession(this.codec);
    }

    @Override
    public List<Session> findByMetadata(@NonNull String name, @NonNull String value) {
        Instant now = Instant.now();
        return this.mateJpa.findAll(MATE_ORDER).stream()
            .filter(mate -> !mate.isExpired(now))
            .filter(mate -> mate.hasMetadata(name, value, this.codec))
            .map(m -> m.toSession(this.codec))
            .toList();
    }

    @Override
    public void delete(@NonNull String sessionId) {
        this.transactions.executeWithoutResult(status -> {
            HistoryMate locked = this.mateLocks.findBySessionId(sessionId).orElse(null);
            List<HistoryEvent> events = this.findRows(sessionId);
            if (!events.isEmpty()) {
                this.eventJpa.deleteAllInBatch(events);
            }
            if (locked != null) {
                this.mateJpa.delete(locked);
            }
            this.mateJpa.flush();
        });
    }

    @Override
    public int deleteExpiredSessions(Instant before) {
        List<String> candidates = this.mateJpa.findAll(MATE_ORDER).stream()
            .filter(mate -> mate.isExpired(before))
            .map(HistoryMate::getSessionId)
            .toList();
        int count = 0;
        for (String sessionId : candidates) {
            Boolean removed = this.transactions.execute(status -> {
                HistoryMate locked = this.mateLocks.findBySessionId(sessionId).orElse(null);
                if (locked == null || !locked.isExpired(before)) {
                    return false;
                }
                List<HistoryEvent> events = this.findRows(sessionId);
                if (!events.isEmpty()) {
                    this.eventJpa.deleteAllInBatch(events);
                }
                this.mateJpa.delete(locked);
                this.mateJpa.flush();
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
            this.transactions.executeWithoutResult(status -> {
                HistoryMate mate = lockMate(sessionId);
                HistoryEvent existing = this.eventJpa.findById(event.getId()).orElse(null);
                if (existing != null) {
                    existing.checkSessionMatch(sessionId);
                    return;
                }
                long seq = this.nextSeq(sessionId);
                this.eventJpa.save(HistoryEvent.of(event, seq, this.codec));
                mate.advanceVersion();
                this.mateJpa.flush();
            });
        } catch (DataIntegrityViolationException ex) {
            HistoryEvent winner = this.eventJpa.findById(event.getId()).orElse(null);
            if (winner != null) {
                winner.checkSessionMatch(sessionId);
                return;
            }
            throw ex;
        }
    }

    @Override
    public boolean appendEvents(@NonNull String sessionId, @NonNull List<SessionEvent> events, long expectedVersion) {
        HistoryEvent.validateBatch(sessionId, events);
        Boolean appended = this.transactions.execute(status -> {
            HistoryMate mate = lockMate(sessionId);
            if (!mate.matchesVersion(expectedVersion)) {
                return false;
            }
            List<HistoryEvent> existing = this.eventJpa.findAllById(events.stream().map(SessionEvent::getId).toList());
            HistoryEvent.ensureAllNew(existing);
            long seq = this.nextSeq(sessionId);
            List<HistoryEvent> rows = new ArrayList<>(events.size());
            for (SessionEvent event : events) {
                rows.add(HistoryEvent.of(event, seq++, this.codec));
            }
            this.eventJpa.saveAll(rows);
            mate.advanceVersion();
            this.mateJpa.flush();
            return true;
        });
        return Boolean.TRUE.equals(appended);
    }

    @Override
    public long getEventVersion(@NonNull String sessionId) {
        return this.mateJpa.findById(sessionId).map(HistoryMate::getEventVersion).orElse(0L);
    }

    @Override
    public List<SessionEvent> findEvents(@NonNull String sessionId, EventFilter filter) {
        List<SessionEvent> events = this.findRows(sessionId).stream().map(row -> row.toEvent(this.codec)).toList();
        return filter.apply(events);
    }

    List<HistoryEvent> findRows(String sessionId) {
        Specification<HistoryEvent> spec = (root, query, cb) -> cb.equal(root.get("sessionId"), sessionId);
        return this.eventSpecJpa.findAll(spec, EVENT_ORDER);
    }

    SessionEvent toEvent(HistoryEvent row) {
        return row.toEvent(this.codec);
    }

    private HistoryMate lockMate(String sessionId) {
        return this.mateLocks.findBySessionId(sessionId)
            .orElseThrow(() -> new IllegalArgumentException("Session not found: " + sessionId));
    }

    private long nextSeq(String sessionId) {
        Specification<HistoryEvent> spec = (root, query, cb) -> cb.equal(root.get("sessionId"), sessionId);
        List<HistoryEvent> top = this.eventSpecJpa.findAll(spec,
            PageRequest.of(0, 1, LAST_SEQ)).getContent();
        return top.isEmpty() ? 1L : top.getFirst().getSeq() + 1L;
    }

}
