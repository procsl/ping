package cn.procsl.ping.boot.ai.core;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@Transactional
public class ToolSettingService {

    public static final String TOOL_CONFIRMATIONS_METADATA = "tool_confirmations";

    private final ToolRegistry registry;
    private final AgentSettings agentSettings;

    public ToolSettingService(ToolRegistry registry, AgentSettings agentSettings) {
        this.registry = Objects.requireNonNull(registry, "toolRegistry 不能为空");
        this.agentSettings = Objects.requireNonNull(agentSettings, "agentSettings 不能为空");
    }

    @Transactional(readOnly = true)
    public List<ToolConfig> listGlobal() {
        Map<String, Boolean> stored = storedSettings();
        return registry.descriptors().stream()
            .map(tool -> new ToolConfig(
                tool.name(),
                tool.description(),
                tool.defaultRequiresConfirmation(),
                stored.getOrDefault(tool.name(), tool.defaultRequiresConfirmation())))
            .toList();
    }

    public List<ToolConfig> updateGlobal(Map<String, Boolean> confirmations) {
        if (confirmations == null) {
            throw invalid("tools 不能为空");
        }
        Map<String, Boolean> normalized = normalize(confirmations);
        if (normalized.isEmpty()) {
            return listGlobal();
        }
        Map<String, Boolean> merged = new LinkedHashMap<>(storedSettings());
        merged.putAll(normalized);
        agentSettings.writeGlobal(
            Map.of(AgentSettings.TOOLS_CONFIRMATIONS, merged), List.of());
        return listGlobal();
    }

    private Map<String, Boolean> globalConfirmations() {
        Map<String, Boolean> stored = storedSettings();
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (ToolRegistry.ToolDescriptor tool : registry.descriptors()) {
            result.put(tool.name(), stored.getOrDefault(tool.name(), tool.defaultRequiresConfirmation()));
        }
        return result;
    }

    public Map<String, Boolean> normalizeSessionConfirmations(Map<String, Boolean> confirmations) {
        if (confirmations == null) {
            return Map.of();
        }
        return normalize(confirmations);
    }

    public Map<String, Boolean> effectiveSessionConfirmations(String sessionId) {
        Map<String, Boolean> effective = new LinkedHashMap<>(globalConfirmations());
        Map<String, Boolean> overrides = sessionOverrides(sessionId);
        for (Map.Entry<String, Boolean> entry : overrides.entrySet()) {
            if (effective.containsKey(entry.getKey())) {
                effective.put(entry.getKey(), entry.getValue());
            }
        }
        return effective;
    }

    public Map<String, Boolean> sessionOverrides(String sessionId) {
        Object raw = agentSettings.sessionOverrides(sessionId)
            .get(AgentSettings.TOOLS_CONFIRMATIONS);
        if (!(raw instanceof Map<?, ?> map)) {
            return Map.of();
        }
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            Boolean value = booleanValue(entry.getValue());
            if (value != null) {
                result.put(entry.getKey().toString(), value);
            }
        }
        return result;
    }

    private Map<String, Boolean> normalize(Map<String, Boolean> confirmations) {
        Map<String, Boolean> known = new LinkedHashMap<>();
        for (ToolRegistry.ToolDescriptor tool : registry.descriptors()) {
            known.put(tool.name(), tool.defaultRequiresConfirmation());
        }
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (Map.Entry<String, Boolean> entry : confirmations.entrySet()) {
            if (!known.containsKey(entry.getKey())) {
                throw invalid("未知工具: " + entry.getKey());
            }
            if (entry.getValue() == null) {
                throw invalid("工具确认设置不能为空: " + entry.getKey());
            }
            result.put(entry.getKey(), entry.getValue());
        }
        return result;
    }

    private Map<String, Boolean> storedSettings() {
        Object raw = agentSettings.globalOverrides().get(AgentSettings.TOOLS_CONFIRMATIONS);
        if (!(raw instanceof Map<?, ?> map)) {
            return new LinkedHashMap<>();
        }
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (Map.Entry<?, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            Boolean value = booleanValue(entry.getValue());
            if (value != null) {
                result.put(entry.getKey().toString(), value);
            }
        }
        return result;
    }

    private static Boolean booleanValue(Object value) {
        if (value instanceof Boolean bool) {
            return bool;
        }
        if (value instanceof String text) {
            if ("true".equalsIgnoreCase(text)) {
                return true;
            }
            if ("false".equalsIgnoreCase(text)) {
                return false;
            }
        }
        return null;
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    public record ToolConfig(String name, String description,
                             boolean defaultRequiresConfirmation,
                             boolean requiresConfirmation) {
    }
}
