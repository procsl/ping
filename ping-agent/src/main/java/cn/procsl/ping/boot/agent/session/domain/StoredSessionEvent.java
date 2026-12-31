package cn.procsl.ping.boot.agent.session.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.support.SessionEventCodec;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

@Getter
@Setter
@Entity
@Table(name = "ai_history_event", uniqueConstraints = {
    @UniqueConstraint(name = "uk_ai_history_event_session_seq", columnNames = {"session_id", "seq"})
})
@NoArgsConstructor
@RepositoryCreator(packageName = "cn.procsl.ping.boot.agent.session.repository")
public class StoredSessionEvent {

    @Id
    @Column(name = "id", length = 64, nullable = false, updatable = false)
    private String id;

    @Column(name = "session_id", length = 64, nullable = false, updatable = false)
    private String sessionId;

    @Column(name = "seq", nullable = false, updatable = false)
    private long seq;

    @Column(name = "event_type", length = 64, nullable = false, updatable = false)
    private String eventType;

    @Column(name = "message_type", length = 32, updatable = false)
    private String messageType;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "text", columnDefinition = "TEXT", updatable = false)
    private String text;

    @Column(name = "payload", columnDefinition = "TEXT", nullable = false, updatable = false)
    private String payload;

    @Column(name = "metadata", columnDefinition = "TEXT", nullable = false, updatable = false)
    private String metadata = "{}";

    public static void validateBatch(String sessionId, List<SessionEvent> events) {
        if (events == null || events.isEmpty()) {
            throw new IllegalArgumentException("events 不能为空");
        }
        Set<String> ids = new HashSet<>();
        for (SessionEvent event : events) {
            if (!sessionId.equals(event.getSessionId())) {
                throw new IllegalArgumentException("事件 sessionId 不匹配: " + event.getSessionId());
            }
            if (!ids.add(event.getId())) {
                throw new IllegalArgumentException("Duplicate session event id: " + event.getId());
            }
        }
    }

    public static void ensureAllNew(List<StoredSessionEvent> existingRows) {
        if (existingRows != null && !existingRows.isEmpty()) {
            throw new IllegalArgumentException("Duplicate session event id: " + existingRows.getFirst().getId());
        }
    }

    public void checkSessionMatch(String sessionId) {
        if (!this.sessionId.equals(sessionId)) {
            throw new IllegalStateException("Duplicate session event id in another session: " + this.id);
        }
    }

    public static StoredSessionEvent of(SessionEvent event, long seq, SessionEventCodec codec) {
        SessionEventCodec.EncodedEvent encoded = codec.encode(event);
        StoredSessionEvent row = new StoredSessionEvent();
        row.setId(event.getId());
        row.setSessionId(event.getSessionId());
        row.setSeq(seq);
        row.setEventType(encoded.type().name());
        row.setMessageType(encoded.messageType() == null ? null : encoded.messageType().name());
        row.setCreatedAt(event.getTimestamp());
        row.setText(encoded.text());
        row.setPayload(encoded.payload());
        row.setMetadata(codec.toJson(event.getMetadata()));
        return row;
    }

    public SessionEvent toEvent(SessionEventCodec codec) {
        SessionEventCodec.EncodedEvent encoded = new SessionEventCodec.EncodedEvent(
            EventType.of(this.eventType),
            this.messageType == null ? null : MessageType.valueOf(this.messageType),
            this.text,
            this.payload);
        return codec.decode(encoded)
            .id(this.id)
            .sessionId(this.sessionId)
            .timestamp(this.createdAt)
            .metadata(codec.fromJsonMap(this.metadata))
            .build();
    }
}
