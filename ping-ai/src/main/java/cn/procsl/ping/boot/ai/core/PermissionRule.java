package cn.procsl.ping.boot.ai.core;

import java.util.Map;
import java.util.regex.Pattern;

/** 按工具名与资源模式匹配的权限规则。 */
public record PermissionRule(String tool, String resource, PermissionEffect effect) {

    public PermissionRule {
        tool = tool == null || tool.isBlank() ? "*" : tool.trim();
        resource = resource == null || resource.isBlank() ? "*" : resource.trim();
        if (effect == null) {
            throw new IllegalArgumentException("effect 不能为空");
        }
    }

    public static PermissionRule of(String tool, String resource, String effect) {
        return new PermissionRule(tool, resource, PermissionEffect.parse(effect));
    }

    public static PermissionRule fromMap(Map<?, ?> map) {
        if (map == null) {
            throw new IllegalArgumentException("权限规则不能为空");
        }
        Object effectValue = map.get("effect");
        return new PermissionRule(
            textOf(map.get("tool")),
            textOf(map.get("resource")),
            effectValue == null ? null : PermissionEffect.parse(textOf(effectValue)));
    }

    public static PermissionRule parseSpec(String spec) {
        if (spec == null || spec.isBlank()) {
            throw new IllegalArgumentException("权限规则格式应为 tool:resource:effect");
        }
        int first = spec.indexOf(':');
        int last = spec.lastIndexOf(':');
        if (first <= 0 || last <= first + 1 || last >= spec.length() - 1) {
            throw new IllegalArgumentException("权限规则格式应为 tool:resource:effect: " + spec);
        }
        String tool = spec.substring(0, first).trim();
        String resource = spec.substring(first + 1, last).trim();
        String effect = spec.substring(last + 1).trim();
        if (resource.isEmpty()) {
            resource = "*";
        }
        return new PermissionRule(tool, resource, PermissionEffect.parse(effect));
    }

    public Map<String, String> toMap() {
        return Map.of("tool", tool, "resource", resource, "effect", effect.value());
    }

    public boolean matches(String toolName, String toolResource) {
        String name = toolName == null ? "" : toolName;
        String res = toolResource == null ? "" : toolResource;
        return wildcardMatches(tool, name) && wildcardMatches(resource, res);
    }

    static boolean wildcardMatches(String pattern, String value) {
        if ("*".equals(pattern) || pattern.equals(value)) {
            return true;
        }
        StringBuilder regex = new StringBuilder(pattern.length() * 2);
        for (int i = 0; i < pattern.length(); i++) {
            char ch = pattern.charAt(i);
            if (ch == '*') {
                regex.append(".*");
            } else if (ch == '?') {
                regex.append('.');
            } else {
                regex.append(Pattern.quote(String.valueOf(ch)));
            }
        }
        return Pattern.compile(regex.toString(), Pattern.DOTALL).matcher(value).matches();
    }

    private static String textOf(Object value) {
        return value == null ? null : value.toString();
    }
}
