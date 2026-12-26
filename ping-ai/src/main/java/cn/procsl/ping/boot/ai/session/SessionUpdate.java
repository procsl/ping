package cn.procsl.ping.boot.ai.session;

import java.util.List;
import java.util.Map;
import java.util.Set;

public record SessionUpdate(Set<String> provided, String title, Long agentId,
                            Long modelId, String modelName, String reasoningEffort,
                            Map<String, Boolean> toolConfirmations, Boolean archived) {

    private static final Set<String> CONFIG_FIELDS = Set.of(
        "agentId", "modelId", "modelName", "reasoningEffort", "toolConfirmations");
    private static final List<String> CONFIG_FIELD_LIST = List.of(
        "agentId", "modelId", "modelName", "reasoningEffort", "toolConfirmations");

    public SessionUpdate {
        provided = provided == null ? Set.of() : Set.copyOf(provided);
    }

    public static SessionUpdate titleOnly(String title) {
        return new SessionUpdate(Set.of("title"), title, null, null, null, null, null, null);
    }

    public static SessionUpdate config(Long agentId, Long modelId, String modelName,
                                       Map<String, Boolean> toolConfirmations, String reasoningEffort) {
        return new SessionUpdate(CONFIG_FIELDS, null, agentId, modelId, modelName,
            reasoningEffort, toolConfirmations, null);
    }

    public boolean has(String field) {
        return provided.contains(field);
    }

    public boolean hasAny(List<String> fields) {
        return fields.stream().anyMatch(provided::contains);
    }

    public boolean hasAnyConfig() {
        return hasAny(CONFIG_FIELD_LIST);
    }
}
