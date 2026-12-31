package cn.procsl.ping.boot.agent.cli;

import java.time.Duration;

public record CliRunOptions(String message, boolean continueSession, String sessionId,
                            String workspaceId, String directory, String provider, String model,
                            String reasoningEffort, String title,
                            CliOutputFormat format, boolean autoApprove, Duration timeout) {

    public CliRunOptions {
        format = format == null ? CliOutputFormat.DEFAULT : format;
    }
}
