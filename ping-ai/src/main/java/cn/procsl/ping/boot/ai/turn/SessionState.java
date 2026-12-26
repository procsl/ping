package cn.procsl.ping.boot.ai.turn;

public record SessionState(String status, String stopReason, PendingApproval pendingApproval) {
}
