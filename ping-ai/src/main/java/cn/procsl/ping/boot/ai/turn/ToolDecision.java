package cn.procsl.ping.boot.ai.turn;

public record ToolDecision(String toolCallId, boolean approved, String message) {

    public ToolDecision {
        if (toolCallId == null || toolCallId.isBlank()) {
            throw new IllegalArgumentException("toolCallId 不能为空");
        }
    }
}
