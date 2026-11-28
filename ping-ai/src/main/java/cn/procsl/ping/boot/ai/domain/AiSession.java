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

/**
 * 会话（Q13/Q23：软删除，消息不物理删除）
 */
@Getter
@Setter
@Entity
@Table(name = "ai_session")
@NoArgsConstructor
@RepositoryCreator
public class AiSession implements Serializable {

    @Id
    @TableGenerator(name = "ping_sequence")
    @GeneratedValue(strategy = GenerationType.TABLE, generator = "ping_sequence")
    Long id;

    /**
     * 首轮用户消息前 30 多字截断（Q25）
     */
    @Column(length = 100)
    String title;

    /**
     * 软删除标记（Q23/Q24：不物理删除，无恢复）
     */
    @Column(nullable = false)
    boolean deleted;

    @Column(name = "create_date")
    LocalDateTime createDate;
}
