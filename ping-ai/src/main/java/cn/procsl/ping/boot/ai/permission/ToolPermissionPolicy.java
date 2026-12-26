package cn.procsl.ping.boot.ai.permission;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.tool.metadata.ToolMetadata;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

/** 汇总粗粒度工具确认开关与细粒度规则的工具权限策略。 */
public final class ToolPermissionPolicy {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final List<PermissionRule> rules;
    private final Map<String, Boolean> confirmations;

    public ToolPermissionPolicy(List<PermissionRule> rules, Map<String, Boolean> confirmations) {
        this.rules = rules == null ? List.of() : List.copyOf(rules);
        this.confirmations = confirmations == null ? Map.of() : Map.copyOf(confirmations);
    }

    public static ToolPermissionPolicy fromConfirmations(Map<String, Boolean> confirmations) {
        return new ToolPermissionPolicy(List.of(), confirmations);
    }

    public List<PermissionRule> rules() {
        return rules;
    }

    public Map<String, Boolean> confirmations() {
        return confirmations;
    }

    public PermissionEffect effectOf(String toolName, String arguments, ToolMetadata metadata) {
        String name = toolName == null ? "" : toolName;
        PermissionEffect matched = null;
        if (!rules.isEmpty()) {
            String resource = resourceOf(name, arguments);
            for (PermissionRule rule : rules) {
                if (rule.matches(name, resource)) {
                    matched = rule.effect();
                }
            }
        }
        if (matched != null) {
            return matched;
        }
        Boolean confirm = confirmations.get(name);
        boolean requiresConfirm = confirm != null
            ? confirm
            : metadata != null && metadata.requiresConfirmation();
        return requiresConfirm ? PermissionEffect.ASK : PermissionEffect.ALLOW;
    }

    public boolean requiresConfirmation(AssistantMessage.ToolCall call, ToolMetadata metadata) {
        if (call == null) {
            return false;
        }
        return effectOf(call.name(), call.arguments(), metadata) != PermissionEffect.ALLOW;
    }

    public ToolCallConfirmationPolicy asConfirmationPolicy() {
        return this::requiresConfirmation;
    }

    public static String resourceOf(String toolName, String arguments) {
        if (arguments == null || arguments.isBlank()) {
            return "";
        }
        JsonNode root;
        try {
            root = JSON.readTree(arguments);
        } catch (RuntimeException error) {
            return "";
        }
        if (root == null || !root.isObject()) {
            return "";
        }
        List<String> keys = switch (toolName) {
            case "shell", "bash" -> List.of("command", "cmd");
            case "read", "write", "edit" -> List.of("path", "file_path", "filePath", "file_id", "fileId");
            case "glob" -> List.of("pattern", "glob");
            case "grep" -> List.of("pattern", "regex", "query");
            default -> List.of();
        };
        for (String key : keys) {
            JsonNode value = root.get(key);
            if (value != null && value.isString() && !value.asString().isBlank()) {
                return value.asString().trim();
            }
        }
        return "";
    }
}
