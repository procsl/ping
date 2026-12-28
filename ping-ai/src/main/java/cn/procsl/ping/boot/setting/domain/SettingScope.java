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

@Getter
@Setter
@Entity
@Table(name = "setting_scope",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_scope_namespace_name",
        columnNames = {"namespace_key", "name"}))
@NoArgsConstructor
@RepositoryCreator(packageName = "cn.procsl.ping.boot.setting.repository")
public class SettingScope {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "namespace_key", length = 64, nullable = false)
    private String namespace;

    @Column(name = "name", length = 64, nullable = false)
    private String name;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "description", length = 500)
    private String description;

    @Version
    @Column(name = "version", nullable = false, columnDefinition = "bigint default 0")
    private Long version;
}
