package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.domain.ToolConfirmationSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/** 全局与按会话的工具确认设置。 */
@Service
@Transactional
public class ToolSettingService {

    public static final String TOOL_CONFIRMATIONS_METADATA = "tool_confirmations";

    private final ToolRegistry registry;
    private final JpaRepository<ToolConfirmationSetting, String> settings;

    public ToolSettingService(ToolRegistry registry,
                              JpaRepository<ToolConfirmationSetting, String> settings) {
        this.registry = Objects.requireNonNull(registry, "toolRegistry 不能为空");
        this.settings = Objects.requireNonNull(settings, "toolSettingRepository 不能为空");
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
        Map<String, ToolConfirmationSetting> existing = settings.findAll().stream()
            .collect(Collectors.toMap(ToolConfirmationSetting::getToolName, Function.identity()));
        Instant now = Instant.now();
        for (Map.Entry<String, Boolean> entry : normalized.entrySet()) {
            ToolConfirmationSetting setting = existing.get(entry.getKey());
            if (setting == null) {
                setting = new ToolConfirmationSetting();
                setting.setToolName(entry.getKey());
            }
            setting.setRequiresConfirmation(entry.getValue());
            setting.setUpdatedAt(now);
            settings.save(setting);
        }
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

    public Map<String, Boolean> effectiveSessionConfirmations(Map<String, Object> metadata) {
        Map<String, Boolean> effective = new LinkedHashMap<>(globalConfirmations());
        Map<String, Boolean> overrides = sessionOverrides(metadata);
        for (Map.Entry<String, Boolean> entry : overrides.entrySet()) {
            if (effective.containsKey(entry.getKey())) {
                effective.put(entry.getKey(), entry.getValue());
            }
        }
        return effective;
    }

    public Map<String, Boolean> sessionOverrides(Map<String, Object> metadata) {
        if (metadata == null) {
            return Map.of();
        }
        Object raw = metadata.get(TOOL_CONFIRMATIONS_METADATA);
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
        Map<String, Boolean> result = new LinkedHashMap<>();
        for (ToolConfirmationSetting setting : settings.findAll()) {
            result.put(setting.getToolName(), setting.isRequiresConfirmation());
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
