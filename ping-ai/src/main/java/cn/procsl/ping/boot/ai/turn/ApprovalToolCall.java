package cn.procsl.ping.boot.ai.turn;

public record ApprovalToolCall(String key, String name, String arguments, boolean awaitingDecision) {
}
