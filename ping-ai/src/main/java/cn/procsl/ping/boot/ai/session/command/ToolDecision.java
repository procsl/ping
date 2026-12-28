package cn.procsl.ping.boot.ai.session.command;

public record ToolDecision(String toolCallId, boolean approved, String message) {

    public ToolDecision {
        if (toolCallId == null || toolCallId.isBlank()) {
            throw new IllegalArgumentException("toolCallId 不能为空");
        }
    }

    public static ToolDecision allow(String toolCallId) {
        return new ToolDecision(toolCallId, true, null);
    }

    public static ToolDecision deny(String toolCallId, String message) {
        return new ToolDecision(toolCallId, false, message);
    }
}
