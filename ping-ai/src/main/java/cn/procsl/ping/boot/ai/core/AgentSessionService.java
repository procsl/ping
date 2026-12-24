package cn.procsl.ping.boot.ai.core;

import reactor.core.publisher.Flux;

/** AI 会话操作入口。 */
public interface AgentSessionService {

    Flux<AgentEvent> chat(String sessionId, String text, ToolConfirmation confirmation);

    void cancel(String sessionId);

    @FunctionalInterface
    interface ToolConfirmation {

        ToolDecision confirm(String toolCallId, String name, String arguments);
    }

    record ToolDecision(String toolCallId, boolean approved, String message) {

        public ToolDecision {
            if (toolCallId == null || toolCallId.isBlank()) {
                throw new IllegalArgumentException("toolCallId 不能为空");
            }
        }
    }
}
