package cn.procsl.ping.boot.ai.v2.output;

import java.util.List;

public record PendingApproval(String questionId, List<Call> calls) {

    public PendingApproval {
        if (questionId == null || questionId.isBlank()) {
            throw new IllegalArgumentException("questionId 不能为空");
        }
        calls = calls == null ? List.of() : List.copyOf(calls);
    }

    public record Call(String key, String name, String arguments, boolean awaitingDecision) {
    }
}
