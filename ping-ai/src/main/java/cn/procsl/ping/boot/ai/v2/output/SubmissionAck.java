package cn.procsl.ping.boot.ai.v2.output;

public record SubmissionAck(String type, String inputId, String turnId, String queueItemId) {

    public static final String STARTED = "STARTED";
    public static final String ENQUEUED = "ENQUEUED";
    public static final String APPLIED = "APPLIED";

    public static SubmissionAck started(String inputId, String turnId) {
        return new SubmissionAck(STARTED, inputId, turnId, null);
    }

    public static SubmissionAck enqueued(String inputId, String queueItemId) {
        return new SubmissionAck(ENQUEUED, inputId, null, queueItemId);
    }

    public static SubmissionAck applied(String inputId) {
        return new SubmissionAck(APPLIED, inputId, null, null);
    }
}
