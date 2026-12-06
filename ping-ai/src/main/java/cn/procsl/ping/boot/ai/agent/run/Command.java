package cn.procsl.ping.boot.ai.agent.run;

import cn.procsl.ping.boot.ai.agent.AgentService;

/** 单入口命令。 */
public record Command(
    String sessionId,
    Action action,
    String expectedRunId,
    Status expectedStatus,
    String text,
    String approvalId,
    String toolCallId,
    AgentService.ToolDecision decision
) {

    public static Command sync(String sessionId) {
        return new Command(sessionId, Action.SYNC, null, null, null, null, null, null);
    }

    public static Command sendMessage(String sessionId, String text, String expectedRunId, Status expectedStatus) {
        return new Command(sessionId, Action.SEND_MESSAGE, expectedRunId, expectedStatus, text, null, null, null);
    }

    public static Command submitDecision(String sessionId, String approvalId, String toolCallId,
                                            AgentService.ToolDecision decision,
                                            String expectedRunId, Status expectedStatus) {
        return new Command(sessionId, Action.SUBMIT_TOOL_DECISION, expectedRunId, expectedStatus, null,
            approvalId, toolCallId, decision);
    }

    public static Command cancel(String sessionId, String expectedRunId, Status expectedStatus) {
        return new Command(sessionId, Action.CANCEL_RUN, expectedRunId, expectedStatus, null, null, null, null);
    }
}
