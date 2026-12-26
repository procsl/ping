package cn.procsl.ping.boot.ai.session;

import java.util.Map;

public record SessionConfig(Long agentId, Long modelId, String modelName,
                            Map<String, Boolean> toolConfirmations,
                            String reasoningEffort) {
}
