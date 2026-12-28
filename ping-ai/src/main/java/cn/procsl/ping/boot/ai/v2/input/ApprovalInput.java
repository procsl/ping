package cn.procsl.ping.boot.ai.v2.input;

import java.util.List;

public record ApprovalInput(String questionId, List<ToolDecision> decisions, String inputId) {

    public ApprovalInput(String questionId, List<ToolDecision> decisions) {
        this(questionId, decisions, null);
    }

    public ApprovalInput {
        if (questionId == null || questionId.isBlank()) {
            throw new IllegalArgumentException("questionId 不能为空");
        }
        decisions = decisions == null ? List.of() : List.copyOf(decisions);
    }
}
