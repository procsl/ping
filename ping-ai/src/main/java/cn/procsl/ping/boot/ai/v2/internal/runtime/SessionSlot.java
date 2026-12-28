package cn.procsl.ping.boot.ai.v2.internal.runtime;

import cn.procsl.ping.boot.ai.v2.output.StreamEvent;
import cn.procsl.ping.boot.ai.v2.output.SubmissionAck;
import reactor.core.publisher.Sinks;
import cn.procsl.ping.boot.ai.v2.internal.turn.TurnExecutor;

import java.util.LinkedHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

final class SessionSlot {

    final ReentrantLock lock = new ReentrantLock();
    final Sinks.Many<StreamEvent<?>> hub = Sinks.many().replay().limit(256);
    final LinkedHashMap<String, SubmissionAck> handled = new LinkedHashMap<>(64, 0.75f, true);

    ActiveRun active;
    boolean queuePaused;
    boolean drainScheduled;

    static final class ActiveRun {
        final String turnId;
        final Sinks.Empty<Void> cancellation = Sinks.empty();
        final AtomicBoolean cancelled = new AtomicBoolean(false);
        volatile TurnExecutor.Result outcome;

        ActiveRun(String turnId) {
            this.turnId = turnId;
        }
    }

    void publish(StreamEvent<?> event) {
        synchronized (hub) {
            hub.tryEmitNext(event);
        }
    }

    void remember(String inputId, SubmissionAck ack) {
        handled.put(inputId, ack);
        while (handled.size() > 500) {
            handled.remove(handled.keySet().iterator().next());
        }
    }

    void closeSlot() {
        drainScheduled = false;
        active = null;
        hub.tryEmitComplete();
    }
}
