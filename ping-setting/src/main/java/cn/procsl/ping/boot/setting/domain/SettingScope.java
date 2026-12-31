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

import java.util.Objects;
import java.util.regex.Pattern;

@Getter
@Setter(AccessLevel.PROTECTED)
@Entity
@Table(name = "setting_scope",
    uniqueConstraints = @UniqueConstraint(name = "uk_setting_scope_namespace_name",
        columnNames = {"namespace_key", "name"}))
@NoArgsConstructor
@RepositoryCreator(packageName = "cn.procsl.ping.boot.setting.repository")
public class SettingScope {

    private static final Pattern NAME_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]*$");
    private static final int MAX_NAME_LENGTH = 64;
    private static final int MAX_DESCRIPTION_LENGTH = 500;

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

    public static SettingScope of(String namespace, String name, int sortOrder, String description) {
        SettingScope scope = new SettingScope();
        scope.namespace = namespace;
        scope.name = requireName(name);
        scope.sortOrder = sortOrder;
        scope.description = cleanDescription(description);
        return scope;
    }

    public boolean apply(int nextSortOrder, String nextDescription) {
        String clean = cleanDescription(nextDescription);
        if (this.sortOrder == nextSortOrder && Objects.equals(this.description, clean)) {
            return false;
        }
        this.sortOrder = nextSortOrder;
        this.description = clean;
        return true;
    }

    public static String requireName(String name) {
        if (name == null || name.isBlank()) {
            throw new SettingException("SETTING_INVALID_SCOPE", "作用域名称不能为空");
        }
        if (name.length() > MAX_NAME_LENGTH || !NAME_PATTERN.matcher(name).matches()) {
            throw new SettingException("SETTING_INVALID_SCOPE",
                "作用域名称只支持小写字母、数字、下划线、中划线，且以小写字母开头: " + name);
        }
        return name;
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
