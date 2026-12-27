package cn.procsl.ping.boot.ai.session;

import java.util.Map;
import java.util.Set;

public record SessionUpdateCommand(Set<String> provided, String title, Long agentId,
                                   Long modelId, String modelName, String reasoningEffort,
                                   Map<String, Boolean> toolConfirmations, Boolean archived,
                                   boolean cancel, Integer userMessageIndex,
                                   boolean generateTitle) {

    public SessionUpdateCommand {
        provided = provided == null ? Set.of() : Set.copyOf(provided);
        toolConfirmations = toolConfirmations == null ? null : Map.copyOf(toolConfirmations);
    }

    public boolean has(String field) {
        return provided.contains(field);
    }
}
