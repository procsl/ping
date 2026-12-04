package cn.procsl.ping.boot.ai.agent;

import org.springframework.ai.model.tool.ToolCallDecision;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.function.Consumer;

/** 一次 Agent 执行的运行态：事件日志、订阅者、暂停状态和中断信号。 */
final class RunState {

    private final String runId;
    private final String sessionId;
    private final String requestId;
    private final List<RunEvent> events = new ArrayList<>();
    private final Set<Consumer<RunEvent>> subscribers = new CopyOnWriteArraySet<>();
    private final Map<String, ToolCallDecision> decisions = new ConcurrentHashMap<>();
    private final Map<String, String> inputs = new ConcurrentHashMap<>();
    private final Object lock = new Object();

    private volatile RunStatus status = RunStatus.RUNNING;
    private volatile long seq;
    private volatile PausedState paused;
    private volatile boolean interruptRequested;
    private volatile String interruptReason;
    private volatile Sinks.Empty<Void> interruptSignal;
    private volatile String currentMessageId;
    private volatile String currentText = "";
    private volatile String currentReasoning = "";

    RunState(String runId, String sessionId, String requestId) {
        this.runId = runId;
        this.sessionId = sessionId;
        this.requestId = requestId;
    }

    String runId() {
        return runId;
    }

    String sessionId() {
        return sessionId;
    }

    String requestId() {
        return requestId;
    }

    RunStatus status() {
        return status;
    }

    void status(RunStatus status) {
        this.status = status;
    }

    PausedState paused() {
        return paused;
    }

    void paused(PausedState paused) {
        this.paused = paused;
    }

    boolean interruptRequested() {
        return interruptRequested;
    }

    void requestInterrupt(String reason) {
        this.interruptRequested = true;
        this.interruptReason = reason;
    }

    String interruptReason() {
        return interruptReason;
    }

    Sinks.Empty<Void> interruptSignal() {
        return interruptSignal;
    }

    void interruptSignal(Sinks.Empty<Void> interruptSignal) {
        this.interruptSignal = interruptSignal;
    }

    Map<String, ToolCallDecision> decisions() {
        return decisions;
    }

    Map<String, String> inputs() {
        return inputs;
    }

    Object lock() {
        return lock;
    }

    String currentMessageId() {
        return currentMessageId;
    }

    void currentMessageId(String currentMessageId) {
        this.currentMessageId = currentMessageId;
    }

    String currentText() {
        return currentText;
    }

    void currentText(String currentText) {
        this.currentText = currentText;
    }

    String currentReasoning() {
        return currentReasoning;
    }

    void currentReasoning(String currentReasoning) {
        this.currentReasoning = currentReasoning;
    }

    RunEvent publish(String type, Map<String, Object> data) {
        RunEvent event;
        synchronized (events) {
            event = new RunEvent(++seq, runId, sessionId, type, data, java.time.Instant.now());
            events.add(event);
            for (Consumer<RunEvent> subscriber : subscribers) {
                try {
                    subscriber.accept(event);
                } catch (RuntimeException ignored) {
                    // 单个订阅者失败不能影响 run 本身
                }
            }
        }
        return event;
    }

    void subscribe(long lastSeq, Consumer<RunEvent> subscriber) {
        synchronized (events) {
            subscribers.add(subscriber);
            for (RunEvent event : events) {
                if (event.seq() > lastSeq) {
                    subscriber.accept(event);
                }
            }
        }
    }

    void unsubscribe(Consumer<RunEvent> subscriber) {
        subscribers.remove(subscriber);
    }

    List<RunEvent> events() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    Map<String, Object> summary() {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("runId", runId);
        summary.put("sessionId", sessionId);
        summary.put("requestId", requestId);
        summary.put("status", status.name());
        summary.put("seq", seq);
        return summary;
    }
}
