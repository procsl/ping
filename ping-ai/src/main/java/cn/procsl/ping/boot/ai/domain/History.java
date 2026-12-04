package cn.procsl.ping.boot.ai.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.TableGenerator;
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

    @Id
    @TableGenerator(name = "ping_sequence")
    @GeneratedValue(strategy = GenerationType.TABLE, generator = "ping_sequence")
    Long id;

    @Column(name = "session_id", nullable = false)
    Long sessionId;

    @Column(name = "parent_id", nullable = false)
    Long parentId;

    @Column(name = "message_type", nullable = false, length = 20)
    String messageType;

    @Column(nullable = false, columnDefinition = "TEXT")
    String content;

    @Column(name = "create_date")
    LocalDateTime createDate;
}
