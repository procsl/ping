package cn.procsl.ping.boot.setting.domain;

import cn.procsl.ping.boot.jpa.support.RepositoryCreator;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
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
@Table(name = "setting_value",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_value_namespace_scope_key",
        columnNames = {"namespace_key", "scope_name", "scope_id", "setting_key"}),
    indexes = @Index(name = "idx_setting_value_namespace_key",
        columnList = "namespace_key,setting_key"))
@NoArgsConstructor
@RepositoryCreator(packageName = "cn.procsl.ping.boot.setting.repository")
public class SettingValue {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "namespace_key", length = 64, nullable = false)
    private String namespace;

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

    @Version
    @Column(name = "version", nullable = false, columnDefinition = "bigint default 0")
    private Long version;
}
