package cn.procsl.ping.boot.ai.v2.internal.runtime;

import cn.procsl.ping.boot.ai.v2.output.StreamEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class SessionStreams {

    private final Map<String, Sinks.Many<StreamEvent<?>>> hubs = new ConcurrentHashMap<>();
    private final Map<String, Sinks.Empty<Void>> cancellations = new ConcurrentHashMap<>();

    void publish(String sessionId, StreamEvent<?> event) {
        Sinks.Many<StreamEvent<?>> hub = hubs.computeIfAbsent(sessionId, id -> Sinks.many().replay().limit(256));
        synchronized (hub) {
            hub.tryEmitNext(event);
        }
    }

    Flux<StreamEvent<?>> flux(String sessionId) {
        return hubs.computeIfAbsent(sessionId, id -> Sinks.many().replay().limit(256)).asFlux();
    }

    Sinks.Empty<Void> newCancellation(String sessionId) {
        Sinks.Empty<Void> sink = Sinks.empty();
        cancellations.put(sessionId, sink);
        return sink;
    }

    void clearCancellation(String sessionId, Sinks.Empty<Void> sink) {
        cancellations.remove(sessionId, sink);
    }

    void cancel(String sessionId) {
        Sinks.Empty<Void> sink = cancellations.get(sessionId);
        if (sink != null) sink.tryEmitEmpty();
    }

    void close() {
        for (Sinks.Empty<Void> sink : cancellations.values()) sink.tryEmitEmpty();
        cancellations.clear();
        for (Sinks.Many<StreamEvent<?>> hub : hubs.values()) hub.tryEmitComplete();
        hubs.clear();
    }
}
