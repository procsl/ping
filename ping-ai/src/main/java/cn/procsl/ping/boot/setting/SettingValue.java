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
@Table(name = "setting_value",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_value_system_scope_key",
        columnNames = {"system_key", "scope_name", "scope_id", "setting_key"}))
@NoArgsConstructor
@RepositoryCreator
public class SettingValue {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "system_key", length = 64, nullable = false)
    private String system;

    @Column(name = "scope_name", length = 64, nullable = false)
    private String scopeName;

    @Column(name = "scope_id", length = 255, nullable = false)
    private String scopeId;

    @Column(name = "setting_key", length = 200, nullable = false)
    private String settingKey;

    @Column(name = "value_json", columnDefinition = "TEXT", nullable = false)
    private String valueJson;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;
}
