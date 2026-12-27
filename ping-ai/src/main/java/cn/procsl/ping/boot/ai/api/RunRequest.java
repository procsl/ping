package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.run.AgentRunService;

import java.util.List;

public record RunRequest(String sessionId, Boolean continueSession, Boolean fork,
                         String text, List<String> fileIds, List<String> modelFileIds,
                         Long agentId, Long modelId, String modelName, String title,
                         Boolean archived, Boolean auto,
                         List<PermissionRuleInput> permissions, String workspaceId) {

    public RunRequest(String sessionId, Boolean continueSession, Boolean fork,
                      String text, List<String> fileIds, List<String> modelFileIds,
                      Long agentId, Long modelId, String modelName, String title,
                      Boolean archived, Boolean auto, List<PermissionRuleInput> permissions) {
        this(sessionId, continueSession, fork, text, fileIds, modelFileIds, agentId, modelId, modelName,
            title, archived, auto, permissions, null);
    }

    public AgentRunService.RunCommand toCommand() {
        List<PermissionRule> rules = permissions == null ? null : permissions.stream()
            .map(item -> item == null ? null : item.toDomain()).toList();
        if (rules != null && rules.contains(null)) {
            throw new IllegalArgumentException("permissions 中的规则不能为空");
        }
        return new AgentRunService.RunCommand(
            sessionId, continueSession, fork, text, fileIds, modelFileIds,
            agentId, modelId, modelName, title, archived, auto, rules, workspaceId);
    }

    public record PermissionRuleInput(String tool, String resource, String effect) {
        PermissionRule toDomain() {
            return PermissionRule.of(tool, resource, effect);
        }
    }
}
