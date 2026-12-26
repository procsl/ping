package cn.procsl.ping.boot.setting;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "setting_definition",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_definition_system_key",
        columnNames = {"system_key", "setting_key"}))
@NoArgsConstructor
@RepositoryCreator
public class SettingDefinition {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "system_key", length = 64, nullable = false)
    private String system;

    @Column(name = "setting_key", length = 200, nullable = false)
    private String settingKey;

    @Column(name = "value_type", length = 20, nullable = false)
    private String valueType;

    @Column(name = "description", length = 1000, nullable = false)
    private String description;

    @Column(name = "default_value", columnDefinition = "TEXT")
    private String defaultValue;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
