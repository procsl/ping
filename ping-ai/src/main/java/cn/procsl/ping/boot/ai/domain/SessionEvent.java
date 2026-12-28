package cn.procsl.ping.boot.ai.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

/** 会话事件持久化实体（对应 Spring AI SessionEvent）。 */
@Getter
@Setter
@Entity
@Table(name = "ai_session_event", indexes = {
    @Index(name = "idx_ai_session_event_session", columnList = "session_id,seq"),
    @Index(name = "idx_ai_session_event_session_type", columnList = "session_id,event_type,seq")
})
@NoArgsConstructor
public class SessionEvent {

    @Id
    @Column(name = "id", length = 64, nullable = false)
    private String id;

    @Column(name = "session_id", length = 64, nullable = false)
    private String sessionId;

    /** 会话内顺序号，保证事件顺序稳定。 */
    @Column(name = "seq", nullable = false)
    private long seq;

    @Column(name = "event_type", length = 64)
    private String eventType;

    /** SessionEvent 的 JSON 序列化（完整保真）。 */
    @Column(name = "event_json", columnDefinition = "TEXT", nullable = false)
    private String eventJson;
}
