package cn.procsl.ping.boot.ai.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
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

/**
 * 消息（Q17/Q18：content 为全量完整消息 JSON，OpenAI 格式，数据库不干涉原格式）
 */
@Getter
@Setter
@Entity
@Table(name = "ai_message")
@NoArgsConstructor
@RepositoryCreator
public class AiMessage implements Serializable {

    /**
     * 主键，仅存储，不含业务（Q19）
     */
    @Id
    @TableGenerator(name = "ping_sequence")
    @GeneratedValue(strategy = GenerationType.TABLE, generator = "ping_sequence")
    Long id;

    /**
     * 会话 id
     */
    @Column(name = "session_id", nullable = false)
    Long sessionId;

    /**
     * 会话级业务 id：段式生成器 nextId("ai_message_" + sessionId)，游标分页按它排序（Q19/Q28）
     */
    @Column(name = "order_id", nullable = false)
    Long orderId;

    /**
     * USER / ASSISTANT / TOOL
     */
    @Column(name = "message_type", nullable = false, length = 20)
    String messageType;

    /**
     * 全量完整消息 JSON（OpenAI 消息格式 + status，见决策文件「content JSON 结构定义」）
     */
    @Column(nullable = false, columnDefinition = "TEXT")
    String content;

    /**
     * 本轮发给模型的原始请求 JSON（观测面板：请求数据展示，2026-11-27）。
     * 仅 ASSISTANT 消息有；独立列存放避免与 content 嵌套膨胀。
     */
    @Column(name = "request_data", columnDefinition = "TEXT")
    String requestData;

    /**
     * 乐观锁：生成中增量更新用（Q43）
     */
    @Version
    @Column(nullable = false)
    long version;

    @Column(name = "create_date")
    LocalDateTime createDate;
}
