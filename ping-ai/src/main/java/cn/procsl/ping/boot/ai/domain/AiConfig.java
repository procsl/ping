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
 * 配置（config REST：key-value 存可改设置，当前 key=model；
 * 缺省值由 properties 兜底，表里无行即用默认）
 */
@Getter
@Setter
@Entity
@Table(name = "ai_config")
@NoArgsConstructor
@RepositoryCreator
public class AiConfig implements Serializable {

    @Id
    @TableGenerator(name = "ping_sequence")
    @GeneratedValue(strategy = GenerationType.TABLE, generator = "ping_sequence")
    Long id;

    /**
     * 配置键（唯一），如 model
     */
    @Column(name = "config_key", length = 50, nullable = false, unique = true)
    String configKey;

    /**
     * 配置值
     */
    @Column(name = "config_value", columnDefinition = "TEXT")
    String configValue;

    @Column(name = "create_date")
    LocalDateTime createDate;

    @Column(name = "update_date")
    LocalDateTime updateDate;
}
