package cn.procsl.ping.boot.ai.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.TableGenerator;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.time.LocalDateTime;

/** 历史消息：按 sessionId 命名空间组织的消息树，parentId 为 0 表示根节点。 */
@Getter
@Setter
@Entity
@Table(name = "ai_history")
@NoArgsConstructor
@RepositoryCreator
public class History implements Serializable {

    public enum Status {
        RUNNING,
        COMPLETED,
        INTERRUPTED
    }

    @Id
    @TableGenerator(name = "ping_sequence")
    @GeneratedValue(strategy = GenerationType.TABLE, generator = "ping_sequence")
    Long id;

    @Column(name = "session_id", nullable = false)
    Long sessionId;

    @Column(name = "parent_id", nullable = false)
    Long parentId;

    @Column(nullable = false, columnDefinition = "TEXT")
    String content;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    Status status = Status.COMPLETED;

    @Version
    @Column(nullable = false)
    long version;

    @Column(name = "create_date")
    LocalDateTime createDate;
}
