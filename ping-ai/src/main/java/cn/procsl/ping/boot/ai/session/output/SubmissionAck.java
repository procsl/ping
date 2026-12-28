package cn.procsl.ping.boot.ai.session.output;

public record SubmissionAck(String type, String commandId, String turnId, String queueItemId) {

    public static final String STARTED = "STARTED";
    public static final String ENQUEUED = "ENQUEUED";
    public static final String APPLIED = "APPLIED";

    public static SubmissionAck started(String commandId, String turnId) {
        return new SubmissionAck(STARTED, commandId, turnId, null);
    }

    public static SubmissionAck enqueued(String commandId, String queueItemId) {
        return new SubmissionAck(ENQUEUED, commandId, null, queueItemId);
    }

    public static SubmissionAck applied(String commandId) {
        return new SubmissionAck(APPLIED, commandId, null, null);
    }
}
