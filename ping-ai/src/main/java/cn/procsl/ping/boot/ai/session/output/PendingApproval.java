package cn.procsl.ping.boot.ai.session.output;

import org.springaicommunity.session.turn.ToolConfirmationQuestion;

import java.util.List;

public record PendingApproval(String questionId, List<Call> calls) {

    public PendingApproval {
        if (questionId == null || questionId.isBlank()) {
            throw new IllegalArgumentException("questionId 不能为空");
        }
        calls = calls == null ? List.of() : List.copyOf(calls);
    }

    public static PendingApproval from(String questionEventId, ToolConfirmationQuestion question) {
        return new PendingApproval(questionEventId, question.toolCalls().stream()
            .map(call -> new Call(call.key(), call.name(), call.arguments(), call.awaitingDecision()))
            .toList());
    }

    public record Call(String key, String name, String arguments, boolean awaitingDecision) {
    }
}
