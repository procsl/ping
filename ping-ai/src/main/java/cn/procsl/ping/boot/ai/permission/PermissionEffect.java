package cn.procsl.ping.boot.ai.permission;

import com.fasterxml.jackson.annotation.JsonCreator;
import com.fasterxml.jackson.annotation.JsonValue;

import java.util.Locale;

/** 工具权限动作：直接允许、询问用户、直接拒绝。 */
public enum PermissionEffect {

    ALLOW,
    ASK,
    DENY;

    @JsonCreator
    public static PermissionEffect parse(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("effect 不能为空");
        }
        String normalized = value.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "allow" -> ALLOW;
            case "ask" -> ASK;
            case "deny" -> DENY;
            default -> throw new IllegalArgumentException("不支持的权限动作: " + value + "（可选 allow/ask/deny）");
        };
    }

    @JsonValue
    public String value() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }
}
