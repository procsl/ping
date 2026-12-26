package cn.procsl.ping.boot.ai.permission;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;

import cn.procsl.ping.boot.ai.config.AgentSettingKeys;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

@Service
public class PermissionRuleService {

    private static final TypeReference<List<Map<String, Object>>> LIST_TYPE = new TypeReference<>() {
    };

    private final ToolSettingService toolSettings;
    private final JsonMapper json;
    private final RuntimeSettingsResolver settings;

    public PermissionRuleService(ToolSettingService toolSettings, JsonMapper json,
                                 RuntimeSettingsResolver settings) {
        this.toolSettings = toolSettings;
        this.json = json;
        this.settings = settings;
    }

    public List<PermissionRule> globalRules() {
        return PermissionRule.parseRulesValue(
            settings.globalOverrides().get(AgentSettingKeys.PERMISSIONS_RULES));
    }

    public List<PermissionRule> sessionRules(String sessionId) {
        return PermissionRule.parseRulesValue(
            settings.sessionOverrides(sessionId).get(AgentSettingKeys.PERMISSIONS_RULES));
    }

    public List<PermissionRule> parseRulesJson(String jsonText) {
        if (jsonText == null || jsonText.isBlank()) {
            return List.of();
        }
        List<Map<String, Object>> rows;
        try {
            rows = json.readValue(jsonText, LIST_TYPE);
        } catch (RuntimeException error) {
            throw new IllegalArgumentException("权限规则 JSON 解析失败: " + error.getMessage(), error);
        }
        if (rows == null) {
            return List.of();
        }
        List<PermissionRule> result = new ArrayList<>();
        for (Map<String, Object> row : rows) {
            try {
                result.add(PermissionRule.fromMap(row));
            } catch (IllegalArgumentException error) {
                throw new IllegalArgumentException("非法权限规则配置: " + error.getMessage(), error);
            }
        }
        return List.copyOf(result);
    }

    public List<PermissionRule> combine(String sessionId, List<PermissionRule> extraRules) {
        List<PermissionRule> combined = new ArrayList<>(
            globalRules().size() + sessionRules(sessionId).size() + (extraRules == null ? 0 : extraRules.size()));
        combined.addAll(globalRules());
        combined.addAll(sessionRules(sessionId));
        if (extraRules != null) {
            combined.addAll(extraRules);
        }
        return List.copyOf(combined);
    }

    public ToolPermissionPolicy policyFor(String sessionId, List<PermissionRule> extraRules) {
        return policyFor(settings.resolve(sessionId), extraRules);
    }

    public ToolPermissionPolicy policyForSession(org.springframework.ai.session.Session session,
                                                 List<PermissionRule> extraRules) {
        return policyFor(settings.resolve(session.id()), extraRules);
    }

    private ToolPermissionPolicy policyFor(RuntimeSnapshot snapshot, List<PermissionRule> extraRules) {
        List<PermissionRule> combined = new ArrayList<>(snapshot.permissionRules());
        if (extraRules != null) {
            combined.addAll(extraRules);
        }
        Map<String, Boolean> confirmations = toolSettings == null
            ? snapshot.toolConfirmations() : toolSettings.effectiveConfirmations(snapshot);
        return new ToolPermissionPolicy(combined, confirmations);
    }

    public void updateSessionRules(String sessionId, List<PermissionRule> rules) {
        List<Map<String, String>> stored = PermissionRule.normalizeForStorage(rules);
        if (stored.isEmpty()) {
            settings.writeSession(sessionId, Map.of(),
                List.of(AgentSettingKeys.PERMISSIONS_RULES));
        } else {
            settings.writeSession(sessionId,
                Map.of(AgentSettingKeys.PERMISSIONS_RULES, stored), List.of());
        }
    }
}
