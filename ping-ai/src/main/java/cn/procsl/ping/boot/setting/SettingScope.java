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

@Getter
@Setter
@Entity
@Table(name = "setting_scope",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_scope_system_name",
        columnNames = {"system_key", "name"}))
@NoArgsConstructor
@RepositoryCreator
public class SettingScope {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id", nullable = false)
    private Long id;

    @Column(name = "system_key", length = 64, nullable = false)
    private String system;

    @Column(name = "name", length = 64, nullable = false)
    private String name;

    @Column(name = "sort_order", nullable = false)
    private int sortOrder;

    @Column(name = "description", length = 500)
    private String description;
}
