package cn.procsl.ping.boot.ai.tool;
import cn.procsl.ping.boot.ai.common.ServiceException;

import cn.procsl.ping.boot.ai.config.AgentSettingKeys;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

@Service
@Transactional
public class ToolSettingService {

    private final ToolRegistry registry;
    private final RuntimeSettingsResolver settings;

    public ToolSettingService(ToolRegistry registry, RuntimeSettingsResolver settings) {
        this.registry = Objects.requireNonNull(registry, "toolRegistry 不能为空");
        this.settings = Objects.requireNonNull(settings, "runtimeSettings 不能为空");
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
        settings.writeGlobal(
            Map.of(AgentSettingKeys.TOOLS_CONFIRMATIONS, merged), List.of());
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
        return effectiveConfirmations(settings.resolve(sessionId));
    }

    public Map<String, Boolean> effectiveConfirmations(RuntimeSnapshot snapshot) {
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (ToolRegistry.ToolDescriptor tool : registry.descriptors()) {
            result.put(tool.name(), snapshot.toolConfirmations()
                .getOrDefault(tool.name(), tool.defaultRequiresConfirmation()));
        }
        return result;
    }

    public Map<String, Boolean> sessionOverrides(String sessionId) {
        Object raw = settings.sessionOverrides(sessionId)
            .get(AgentSettingKeys.TOOLS_CONFIRMATIONS);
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
        Object raw = settings.globalOverrides().get(AgentSettingKeys.TOOLS_CONFIRMATIONS);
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
