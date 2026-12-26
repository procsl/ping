package cn.procsl.ping.boot.ai.core;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.session.Session;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@Service
public class PermissionRuleService {

    private static final Logger log = LoggerFactory.getLogger(PermissionRuleService.class);
    private static final TypeReference<List<Map<String, Object>>> LIST_TYPE = new TypeReference<>() {
    };

    public static final String METADATA_KEY = "permission_rules";

    private final ToolSettingService toolSettings;
    private final JsonMapper json;
    private final AgentSettings agentSettings;
    private final List<PermissionRule> fixedGlobalRules;

    @Autowired
    public PermissionRuleService(ToolSettingService toolSettings, JsonMapper json,
                                 AgentSettings agentSettings) {
        this.toolSettings = toolSettings;
        this.json = json;
        this.agentSettings = agentSettings;
        this.fixedGlobalRules = List.of();
    }

    public PermissionRuleService(ToolSettingService toolSettings, JsonMapper json,
                                 String globalRulesJson) {
        this.toolSettings = toolSettings;
        this.json = json;
        this.agentSettings = null;
        this.fixedGlobalRules = parseRulesJson(globalRulesJson);
    }

    public List<PermissionRule> globalRules() {
        if (agentSettings == null) {
            return fixedGlobalRules;
        }
        return parseRulesValue(agentSettings.globalOverrides().get(AgentSettings.PERMISSIONS_RULES));
    }

    public List<PermissionRule> sessionRules(String sessionId) {
        if (agentSettings == null) {
            return List.of();
        }
        return parseRulesValue(agentSettings.sessionOverrides(sessionId)
            .get(AgentSettings.PERMISSIONS_RULES));
    }

    public List<PermissionRule> sessionRules(Map<String, Object> metadata) {
        return parseMetadataRules(metadata);
    }

    public static List<PermissionRule> parseMetadataRules(Map<String, Object> metadata) {
        if (metadata == null) {
            return List.of();
        }
        return parseRulesValue(metadata.get(METADATA_KEY));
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
        Map<String, Boolean> confirmations = toolSettings == null
            ? Map.of() : toolSettings.effectiveSessionConfirmations(sessionId);
        return new ToolPermissionPolicy(combine(sessionId, extraRules), confirmations);
    }

    public ToolPermissionPolicy policyForSession(Session session, List<PermissionRule> extraRules) {
        if (agentSettings != null) {
            return policyFor(session.id(), extraRules);
        }
        return policyForMetadata(session.metadata(), extraRules);
    }

    public ToolPermissionPolicy policyForMetadata(Map<String, Object> metadata,
                                                  List<PermissionRule> extraRules) {
        List<PermissionRule> combined = new ArrayList<>();
        combined.addAll(globalRules());
        combined.addAll(parseMetadataRules(metadata));
        if (extraRules != null) {
            combined.addAll(extraRules);
        }
        Map<String, Boolean> confirmations = toolSettings == null
            ? Map.of() : toolSettings.effectiveSessionConfirmations("");
        return new ToolPermissionPolicy(combined, confirmations);
    }

    public void updateSessionRules(String sessionId, List<PermissionRule> rules) {
        if (agentSettings == null) {
            throw new IllegalStateException("agentSettings 未配置");
        }
        List<Map<String, String>> stored = normalizeForStorage(rules);
        if (stored.isEmpty()) {
            agentSettings.writeSession(sessionId, Map.of(),
                List.of(AgentSettings.PERMISSIONS_RULES));
        } else {
            agentSettings.writeSession(sessionId,
                Map.of(AgentSettings.PERMISSIONS_RULES, stored), List.of());
        }
    }
}
