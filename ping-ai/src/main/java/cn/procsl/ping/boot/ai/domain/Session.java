package cn.procsl.ping.boot.ai.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** 会话持久化实体（对应 Spring AI Session）。 */
@Getter
@Setter
@Entity
@Table(name = "ai_session")
@NoArgsConstructor
public class Session {

    @Id
    @Column(name = "session_id", length = 64, nullable = false)
    private String sessionId;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "expires_at")
    private Instant expiresAt;

    /** metadata 的 JSON 序列化。 */
    @Column(name = "metadata_json", columnDefinition = "TEXT")
    private String metadataJson;

    /** 事件版本号，用于 appendEvents 乐观并发控制。 */
    @Column(name = "event_version", nullable = false)
    private long eventVersion;
}
