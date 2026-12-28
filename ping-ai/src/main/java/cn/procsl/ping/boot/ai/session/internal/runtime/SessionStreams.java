package cn.procsl.ping.boot.ai.session.internal.runtime;

import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class SessionStreams {

    private final Map<String, Sinks.Many<TimelineEvent<?>>> deltaHubs = new ConcurrentHashMap<>();
    private final Map<String, Sinks.Empty<Void>> cancellations = new ConcurrentHashMap<>();

    void publishDelta(String sessionId, TimelineEvent<?> event) {
        Sinks.Many<TimelineEvent<?>> hub = deltaHub(sessionId);
        synchronized (hub) {
            hub.tryEmitNext(event);
        }
    }

    Flux<TimelineEvent<?>> deltas(String sessionId) {
        return deltaHub(sessionId).asFlux();
    }

    Sinks.Empty<Void> newCancellation(String sessionId, String turnId) {
        Sinks.Empty<Void> sink = Sinks.empty();
        cancellations.put(key(sessionId, turnId), sink);
        return sink;
    }

    void clearCancellation(String sessionId, String turnId, Sinks.Empty<Void> sink) {
        cancellations.remove(key(sessionId, turnId), sink);
    }

    void cancel(String sessionId, String turnId) {
        if (turnId != null) {
            Sinks.Empty<Void> sink = cancellations.get(key(sessionId, turnId));
            if (sink != null) sink.tryEmitEmpty();
            return;
        }
        String prefix = sessionId + ":";
        for (Map.Entry<String, Sinks.Empty<Void>> entry : cancellations.entrySet()) {
            if (entry.getKey().startsWith(prefix)) entry.getValue().tryEmitEmpty();
        }
    }

    void closeSession(String sessionId) {
        cancel(sessionId, null);
        Sinks.Many<TimelineEvent<?>> hub = deltaHubs.remove(sessionId);
        if (hub != null) hub.tryEmitComplete();
    }

    void close() {
        for (Sinks.Empty<Void> sink : cancellations.values()) sink.tryEmitEmpty();
        cancellations.clear();
        for (Sinks.Many<TimelineEvent<?>> hub : deltaHubs.values()) hub.tryEmitComplete();
        deltaHubs.clear();
    }

    private Sinks.Many<TimelineEvent<?>> deltaHub(String sessionId) {
        return deltaHubs.computeIfAbsent(sessionId, id -> Sinks.many().multicast().onBackpressureBuffer(256, false));
    }

    private static String key(String sessionId, String turnId) {
        return sessionId + ":" + turnId;
    }
}
