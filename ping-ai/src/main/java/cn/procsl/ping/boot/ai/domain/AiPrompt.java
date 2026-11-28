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
 * 提示词（Q7/Q8：一律用表里默认记录，按 type 取；当前只读，type 仅有 chat）
 */
@Getter
@Setter
@Entity
@Table(name = "ai_prompt")
@NoArgsConstructor
@RepositoryCreator
public class AiPrompt implements Serializable {

    @Id
    @TableGenerator(name = "ping_sequence")
    @GeneratedValue(strategy = GenerationType.TABLE, generator = "ping_sequence")
    Long id;

    /**
     * 提示词名称，初始记录「默认对话提示词」，后续可在表里改
     */
    @Column(length = 50)
    String name;

    @Column(columnDefinition = "TEXT")
    String content;

    /**
     * 类型，按 type 取默认提示词（代码逻辑）
     */
    @Column(length = 20)
    String type;

    @Column(name = "create_date")
    LocalDateTime createDate;
}
