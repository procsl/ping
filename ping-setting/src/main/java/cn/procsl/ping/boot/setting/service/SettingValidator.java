package cn.procsl.ping.boot.setting.service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

final class SettingValidator {

    private static final Pattern NAMESPACE_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]*$");
    private static final Pattern SCOPE_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]*$");
    private static final Pattern KEY_PATTERN = Pattern.compile("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)*$");
    private static final int MAX_NAMESPACE_LENGTH = 64;
    private static final int MAX_SCOPE_LENGTH = 64;
    private static final int MAX_SCOPE_ID_LENGTH = 255;
    private static final int MAX_KEY_LENGTH = 200;
    private static final int MAX_DESCRIPTION_LENGTH = 1000;
    private static final int MAX_SCOPE_DESCRIPTION_LENGTH = 500;

    private SettingValidator() {
    }

    static String requireNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            throw Settings.invalid("SETTING_INVALID_NAMESPACE", "命名空间不能为空");
        }
        if (namespace.length() > MAX_NAMESPACE_LENGTH || !NAMESPACE_PATTERN.matcher(namespace).matches()) {
            throw Settings.invalid("SETTING_INVALID_NAMESPACE",
                "命名空间只支持小写字母、数字、下划线、中划线，且以小写字母开头: " + namespace);
        }
        return namespace;
    }

    static String requireScopeName(String name) {
        if (name == null || name.isBlank()) {
            throw Settings.invalid("SETTING_INVALID_SCOPE", "作用域名称不能为空");
        }
        if (name.length() > MAX_SCOPE_LENGTH || !SCOPE_PATTERN.matcher(name).matches()) {
            throw Settings.invalid("SETTING_INVALID_SCOPE",
                "作用域名称只支持小写字母、数字、下划线、中划线，且以小写字母开头: " + name);
        }
        return name;
    }

    static String requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw Settings.invalid("SETTING_INVALID_KEY", "设置项 key 不能为空");
        }
        if (key.length() > MAX_KEY_LENGTH || !KEY_PATTERN.matcher(key).matches()) {
            throw Settings.invalid("SETTING_INVALID_KEY",
                "设置项 key 必须是点分小写下划线格式: " + key);
        }
        return key;
    }

    static String normalizeDescription(String description, int maxLength) {
        if (description == null || description.isBlank()) {
            throw Settings.invalid("SETTING_INVALID_ARGUMENT", "描述不能为空");
        }
        String value = description.trim();
        if (value.length() > maxLength) {
            throw Settings.invalid("SETTING_INVALID_ARGUMENT", "描述长度不能超过 " + maxLength);
        }
        return value;
    }

    static int maxDescriptionLength() {
        return MAX_DESCRIPTION_LENGTH;
    }

    static int maxScopeDescriptionLength() {
        return MAX_SCOPE_DESCRIPTION_LENGTH;
    }

    static Settings.ScopeRef requireScope(Settings.ScopeRef scope) {
        if (scope == null) {
            throw Settings.invalid("SETTING_INVALID_SCOPE", "作用域不能为空");
        }
        String name = requireScopeName(scope.name());
        String id = scope.id() == null ? "" : scope.id();
        if (id.length() > MAX_SCOPE_ID_LENGTH) {
            throw Settings.invalid("SETTING_INVALID_SCOPE", "作用域 ID 长度不能超过 " + MAX_SCOPE_ID_LENGTH);
        }
        return new Settings.ScopeRef(name, id);
    }

    static List<Settings.ScopeRef> normalizeScopeRefs(List<Settings.ScopeRef> scopes,
                                                      Set<String> registeredScopes) {
        if (scopes == null || scopes.isEmpty()) {
            return new ArrayList<>();
        }
        List<Settings.ScopeRef> result = new ArrayList<>();
        Set<String> names = new HashSet<>();
        for (Settings.ScopeRef scope : scopes) {
            Settings.ScopeRef normalized = requireScope(scope);
            if (!registeredScopes.contains(normalized.name())) {
                throw Settings.invalid("SETTING_SCOPE_UNKNOWN", "作用域未注册: " + normalized.name());
            }
            if (!names.add(normalized.name())) {
                throw Settings.invalid("SETTING_SCOPE_DUPLICATE", "作用域重复: " + normalized.name());
            }
            result.add(normalized);
        }
        return result;
    }
}
