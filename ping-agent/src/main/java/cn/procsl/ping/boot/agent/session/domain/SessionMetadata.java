package cn.procsl.ping.boot.agent.session.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PostLoad;
import jakarta.persistence.Table;
import jakarta.persistence.Transient;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.springframework.ai.session.Session;
import org.springframework.ai.session.support.SessionEventCodec;
import org.springframework.data.domain.Persistable;

import java.time.Instant;
import java.util.Map;

@Getter
@Setter
@Entity
@Table(name = "ai_history_mate")
@NoArgsConstructor
@RepositoryCreator(packageName = "cn.procsl.ping.boot.agent.session.repository")
public class SessionMetadata implements Persistable<String> {

    @Id
    @Column(name = "session_id", length = 64, nullable = false, updatable = false)
    private String sessionId;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "event_version", nullable = false)
    private long eventVersion;

    @Column(name = "metadata", columnDefinition = "TEXT", nullable = false)
    private String metadata = "{}";

    @Transient
    private boolean newEntity = true;

    @Override
    public String getId() {
        return this.sessionId;
    }

    @Override
    public boolean isNew() {
        return this.newEntity;
    }

    @PostLoad
    void markLoaded() {
        this.newEntity = false;
    }

    public void update(Session session, SessionEventCodec codec) {
        this.sessionId = session.id();
        if (this.createdAt == null) {
            this.createdAt = session.createdAt();
        }
        this.expiresAt = session.expiresAt();
        this.metadata = codec.toJson(session.metadata());
    }

    public void advanceVersion() {
        this.eventVersion = this.eventVersion + 1;
    }

    public boolean matchesVersion(long expectedVersion) {
        return this.eventVersion == expectedVersion;
    }

    public boolean hasMetadata(String name, String value, SessionEventCodec codec) {
        Map<String, Object> map = codec.fromJsonMap(this.metadata);
        return map.containsKey(name) && value.equals(String.valueOf(map.get(name)));
    }

    public boolean isExpired(Instant now) {
        return this.expiresAt != null && !this.expiresAt.isAfter(now);
    }

    public Session toSession(SessionEventCodec codec) {
        return Session.builder()
            .id(this.sessionId)
            .createdAt(this.createdAt)
            .expiresAt(this.expiresAt)
            .metadata(codec.fromJsonMap(this.metadata))
            .build();
    }
}
