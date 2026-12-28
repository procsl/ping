package cn.procsl.ping.boot.ai.session.output;

import java.time.Instant;
import java.util.Map;

public record SessionSnapshot(
    String sessionId,
    Metadata metadata,
    Config config,
    SessionState state
) {

    public record Metadata(String title, boolean archived, Instant createdAt, Instant expiresAt) {
    }

    public record Config(Long agentId, Long modelId, String modelName, String reasoningEffort,
                         String workspaceId, Map<String, Boolean> toolConfirmations) {
        public Config {
            toolConfirmations = toolConfirmations == null ? Map.of() : Map.copyOf(toolConfirmations);
        }
    }
}
