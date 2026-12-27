package cn.procsl.ping.boot.ai.permission;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** 按工具名与资源模式匹配的权限规则。 */
public record PermissionRule(String tool, String resource, PermissionEffect effect) {

    private static final Logger log = LoggerFactory.getLogger(PermissionRule.class);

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

    public static List<PermissionRule> parseJson(String jsonText, JsonMapper json) {
        if (jsonText == null || jsonText.isBlank()) {
            return List.of();
        }
        List<Map<String, Object>> rows;
        try {
            rows = json.readValue(jsonText, new TypeReference<List<Map<String, Object>>>() { });
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("权限规则 JSON 解析失败: " + error.getMessage(), error);
        }
        if (rows == null) {
            return List.of();
        }
        List<PermissionRule> result = new ArrayList<>(rows.size());
        for (Map<String, Object> row : rows) {
            try {
                result.add(fromMap(row));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("非法权限规则配置: " + error.getMessage(), error);
            }
        }
        return List.copyOf(result);
    }

    public static List<PermissionRule> parseRulesValue(Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<PermissionRule> result = new ArrayList<>();
        for (Object item : list) {
            if (item instanceof Map<?, ?> map) {
                try {
                    result.add(PermissionRule.fromMap(map));
                } catch (IllegalArgumentException error) {
                    log.warn("忽略非法权限规则: {}", error.getMessage());
                }
            }
        }
        return List.copyOf(result);
    }

    public static List<Map<String, String>> normalizeForStorage(List<PermissionRule> rules) {
        if (rules == null || rules.isEmpty()) {
            return List.of();
        }
        List<Map<String, String>> result = new ArrayList<>(rules.size());
        for (PermissionRule rule : rules) {
            Map<String, String> item = new LinkedHashMap<>();
            item.put("tool", rule.tool());
            item.put("resource", rule.resource());
            item.put("effect", rule.effect().value());
            result.add(item);
        }
        return List.copyOf(result);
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
