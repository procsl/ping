package cn.procsl.ping.boot.ai.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

/** 全局工具确认设置实体。 */
@Getter
@Setter
@Entity
@Table(name = "ai_tool_confirmation")
@NoArgsConstructor
@RepositoryCreator
public class ToolConfirmationSetting {

    @Id
    @Column(name = "tool_name", length = 200, nullable = false)
    private String toolName;

    @Column(name = "requires_confirmation", nullable = false)
    private boolean requiresConfirmation;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
