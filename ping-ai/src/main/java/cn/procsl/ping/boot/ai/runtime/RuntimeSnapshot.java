package cn.procsl.ping.boot.ai.runtime;

import cn.procsl.ping.boot.ai.permission.PermissionRule;

import java.util.List;
import java.util.Map;

public record RuntimeSnapshot(
    Long agentId,
    ModelRef modelRef,
    String reasoningEffort,
    Map<String, Boolean> toolConfirmations,
    List<PermissionRule> permissionRules
) {

    public RuntimeSnapshot {
        toolConfirmations = toolConfirmations == null ? Map.of() : Map.copyOf(toolConfirmations);
        permissionRules = permissionRules == null ? List.of() : List.copyOf(permissionRules);
    }
}
