package cn.procsl.ping.boot.agent.session.value;

import java.time.Instant;

public final class SessionSnapshot {

    private final String sessionId;
    private final SessionSpecification specification;
    private final boolean archived;
    private final Instant createdAt;
    private final Instant expiresAt;
    private final Status status;

    public SessionSnapshot(String sessionId, SessionSpecification specification, boolean archived,
                           Instant createdAt, Instant expiresAt, Status status) {
        this.sessionId = sessionId;
        this.specification = specification;
        this.archived = archived;
        this.createdAt = createdAt;
        this.expiresAt = expiresAt;
        this.status = status == null ? Status.IDLE : status;
    }

    public String sessionId() {
        return sessionId;
    }

    public SessionSpecification specification() {
        return specification;
    }

    public boolean archived() {
        return archived;
    }

    public Instant createdAt() {
        return createdAt;
    }

    public Instant expiresAt() {
        return expiresAt;
    }

    public Status status() {
        return status;
    }

    public enum Status {
        IDLE, RUNNING, WAITING_APPROVAL
    }
}
