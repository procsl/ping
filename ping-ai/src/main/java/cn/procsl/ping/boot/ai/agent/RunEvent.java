package cn.procsl.ping.boot.ai.agent;

import java.time.Instant;
import java.util.Map;

/**
 * WebSocket 事件信封。seq 在单个 run 内单调递增，用于断线重连后的增量回放。
 */
public record RunEvent(
    long seq,
    String runId,
    String sessionId,
    String type,
    Map<String, Object> data,
    Instant ts
) {
}
