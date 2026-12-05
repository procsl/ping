package cn.procsl.ping.boot.ai.session;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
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

    /** 主键：使用 ping_sequence 表生成的 long ID。 */
    @Id
    @Column(name = "id", nullable = false)
    private Long id;

    /** Spring AI 会话 ID（字符串形式的 long id），只读。 */
    @Getter
    @Setter(AccessLevel.NONE)
    @Column(name = "session_id", length = 64, nullable = false, unique = true, updatable = false)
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

    /** 分配主键，并同步生成字符串形式的 sessionId。 */
    void assignId(Long id) {
        this.id = id;
        this.sessionId = String.valueOf(id);
    }
}
