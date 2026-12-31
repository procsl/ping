package cn.procsl.ping.boot.setting.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import jakarta.persistence.Version;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter
@Entity
@Table(name = "setting_definition",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_definition_namespace_key",
        columnNames = {"namespace_key", "setting_key"}))
@NoArgsConstructor
@RepositoryCreator(packageName = "cn.procsl.ping.boot.setting.repository")
public class SettingDefinition {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "namespace_key", length = 64, nullable = false)
    private String namespace;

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

    @Version
    @Column(name = "version", nullable = false, columnDefinition = "bigint default 0")
    private Long version;
}
