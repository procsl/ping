package cn.procsl.ping.boot.ai.session.command;

import java.util.List;

public record Approval(String questionId, List<ToolDecision> decisions, String commandId) implements Command {

    public Approval(String questionId, List<ToolDecision> decisions) {
        this(questionId, decisions, null);
    }

    public Approval {
        if (questionId == null || questionId.isBlank()) {
            throw new IllegalArgumentException("questionId 不能为空");
        }
        decisions = decisions == null ? List.of() : List.copyOf(decisions);
    }
}
