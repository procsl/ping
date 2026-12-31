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
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

@Getter
@Setter(AccessLevel.PROTECTED)
@Entity
@Table(name = "setting_definition",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_definition_namespace_key",
        columnNames = {"namespace_key", "setting_key"}))
@NoArgsConstructor
@RepositoryCreator(packageName = "cn.procsl.ping.boot.setting.repository")
public class SettingDefinition {

    private static final Pattern KEY_PATTERN =
        Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");
    private static final int MAX_KEY_LENGTH = 200;
    private static final int MAX_DESCRIPTION_LENGTH = 1000;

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

    public static SettingDefinition of(String namespace, String key, String rawValueType,
                                       String description, Object defaultValue) {
        ValueType type = ValueType.parse(rawValueType);
        Object normalizedDefault = defaultValue == null ? null : type.normalize(defaultValue);
        String defaultJson = normalizedDefault == null ? null : type.write(normalizedDefault);
        Instant now = Instant.now();
        SettingDefinition definition = new SettingDefinition();
        definition.namespace = namespace;
        definition.settingKey = requireKey(key);
        definition.valueType = type.code();
        definition.description = cleanDescription(description);
        definition.defaultValue = defaultJson;
        definition.createdAt = now;
        definition.updatedAt = now;
        return definition;
    }

    public boolean apply(String rawValueType, String description, Object defaultValue,
                         List<SettingValue> existingValues) {
        ValueType type = ValueType.parse(rawValueType);
        String nextType = type.code();
        String nextDescription = cleanDescription(description);
        Object normalizedDefault = defaultValue == null ? null : type.normalize(defaultValue);
        boolean typeChanged = !Objects.equals(this.valueType, nextType);
        if (typeChanged && existingValues != null && existingValues.stream()
            .anyMatch(value -> !value.compatibleWith(type))) {
            throw new SettingException("SETTING_INVALID_VALUE",
                "设置项 " + this.settingKey + " 的已有值不兼容新类型 " + nextType);
        }
        boolean changed = false;
        if (typeChanged) {
            this.valueType = nextType;
            changed = true;
        }
        if (!Objects.equals(this.description, nextDescription)) {
            this.description = nextDescription;
            changed = true;
        }
        if (!type.isSameJsonValue(this.defaultValue, normalizedDefault)) {
            this.defaultValue = normalizedDefault == null ? null : type.write(normalizedDefault);
            changed = true;
        }
        if (changed) {
            this.updatedAt = Instant.now();
        }
        return changed;
    }

    public Object decodeDefault() {
        return this.defaultValue == null ? null : type().decode(this.defaultValue);
    }

    public static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new SettingException("SETTING_INVALID_KEY", "设置项 key 不能为空");
        }
        if (key.length() > MAX_KEY_LENGTH || !KEY_PATTERN.matcher(key).matches()) {
            throw new SettingException("SETTING_INVALID_KEY", "设置项 key 必须是点分小写下划线格式: " + key);
        }
        return key;
    }

    ValueType type() {
        return ValueType.parse(this.valueType);
    }

    private static String cleanDescription(String description) {
        if (description == null || description.isBlank()) {
            throw new SettingException("SETTING_INVALID_ARGUMENT", "描述不能为空");
        }
        String value = description.trim();
        if (value.length() > MAX_DESCRIPTION_LENGTH) {
            throw new SettingException("SETTING_INVALID_ARGUMENT",
                "描述长度不能超过 " + MAX_DESCRIPTION_LENGTH);
        }
        return value;
    }
}
