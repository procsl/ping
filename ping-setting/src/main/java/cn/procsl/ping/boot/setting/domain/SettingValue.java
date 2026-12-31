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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;

@Getter
@Setter(AccessLevel.PROTECTED)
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

    public static SettingValue of(String namespace, String scopeName, String scopeId,
                                  SettingDefinition definition, Object rawValue) {
        ValueType type = definition.type();
        SettingValue value = new SettingValue();
        value.namespace = namespace;
        value.scopeName = scopeName;
        value.scopeId = scopeId;
        value.settingKey = definition.getSettingKey();
        value.valueJson = type.write(type.normalize(rawValue));
        value.updatedAt = Instant.now();
        return value;
    }

    public boolean apply(Object rawValue, SettingDefinition definition) {
        ValueType type = definition.type();
        Object normalized = type.normalize(rawValue);
        if (type.isSameJsonValue(this.valueJson, normalized)) {
            return false;
        }
        this.valueJson = type.write(normalized);
        this.updatedAt = Instant.now();
        return true;
    }

    public Object decode(SettingDefinition definition) {
        return definition.type().decode(this.valueJson);
    }

    boolean compatibleWith(ValueType type) {
        try {
            type.decode(this.valueJson);
            return true;
        } catch (SettingException error) {
            return false;
        }
    }
}
