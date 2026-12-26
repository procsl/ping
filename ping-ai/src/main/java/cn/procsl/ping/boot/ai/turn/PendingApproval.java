package cn.procsl.ping.boot.ai.turn;

import java.util.List;

public record PendingApproval(String questionId, List<ApprovalToolCall> toolCalls) {
}
