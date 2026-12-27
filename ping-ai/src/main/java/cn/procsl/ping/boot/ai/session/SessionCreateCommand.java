package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.permission.PermissionRule;

import java.util.List;
import java.util.Map;

public record SessionCreateCommand(String title, Long agentId,
                                   Map<String, Boolean> toolConfirmations,
                                   Long modelId, String modelName, String reasoningEffort,
                                   String sourceSessionId, Integer userMessageIndex,
                                   List<PermissionRule> permissionRules, Boolean archived) {

    public SessionCreateCommand(String title, Long agentId,
                                Map<String, Boolean> toolConfirmations,
                                Long modelId, String modelName, String reasoningEffort,
                                String sourceSessionId, Integer userMessageIndex,
                                List<PermissionRule> permissionRules) {
        this(title, agentId, toolConfirmations, modelId, modelName, reasoningEffort,
            sourceSessionId, userMessageIndex, permissionRules, null);
    }

    public SessionCreateCommand {
        toolConfirmations = toolConfirmations == null ? null : Map.copyOf(toolConfirmations);
        permissionRules = permissionRules == null ? null : List.copyOf(permissionRules);
    }
}
