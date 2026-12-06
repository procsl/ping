package cn.procsl.ping.boot.ai.agent.run;

/** 当前 active run 的快照（null id/status 表示 IDLE）。 */
public record Snapshot(
    String runId,
    String sessionId,
    Status status,
    String pendingApprovalId,
    String toolCallId
) {

    public static Snapshot idle(String sessionId) {
        return new Snapshot(null, sessionId, null, null, null);
    }

    public boolean isIdle() {
        return status == null;
    }
}
