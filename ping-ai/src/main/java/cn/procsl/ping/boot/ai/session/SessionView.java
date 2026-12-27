package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.turn.PendingApproval;

import java.time.Instant;
import java.util.Map;

public record SessionView(String id, String title, Long agentId, Long modelId,
                          String modelName, String reasoningEffort,
                          Map<String, Boolean> toolConfirmations, boolean archived,
                          Instant createdAt, Instant expiresAt,
                          String status, String stopReason,
                          PendingApproval pendingApproval) {
}
