package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.run.AgentRunService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;

import java.util.List;

/** 非交互运行 HTTP 请求体（字段经 SNAKE_CASE 策略序列化）。 */
public record RunRequest(String sessionId, Boolean continueSession, Boolean fork,
                         String text, List<String> fileIds, List<String> modelFileIds,
                         Long agentId, Long modelId, String modelName, String title,
                         Boolean archived, Boolean auto,
                         List<PermissionRuleInput> permissions) {

    public AgentRunService.RunCommand toCommand() {
        List<PermissionRule> rules = permissions == null ? null : permissions.stream()
            .map(item -> item == null ? null : item.toDomain())
            .toList();
        if (rules != null && rules.contains(null)) {
            throw new IllegalArgumentException("permissions 中的规则不能为空");
        }
        return new AgentRunService.RunCommand(
            sessionId, continueSession, fork, text, fileIds, modelFileIds,
            agentId, modelId, modelName, title, archived, auto, rules);
    }

    public record PermissionRuleInput(String tool, String resource, String effect) {

        PermissionRule toDomain() {
            return PermissionRule.of(tool, resource, effect);
        }
    }
}
