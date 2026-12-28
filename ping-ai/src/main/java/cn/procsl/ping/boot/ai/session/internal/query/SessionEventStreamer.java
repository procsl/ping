package cn.procsl.ping.boot.ai.session.internal.query;

import cn.procsl.ping.boot.ai.session.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;

public final class SessionEventStreamer {

    private static final Duration HEARTBEAT = Duration.ofMillis(400);
    private static final int BATCH_SIZE = 200;

    private final SessionStore store;
    private final Function<String, Flux<TimelineEvent<?>>> deltaSource;
    private final Sinks.Many<String> wakeups = Sinks.many().multicast().onBackpressureBuffer(128, false);

    public SessionEventStreamer(SessionStore store, Function<String, Flux<TimelineEvent<?>>> deltaSource) {
        this.store = store;
        this.deltaSource = deltaSource;
    }

    public void wakeup(String sessionId) {
        synchronized (wakeups) {
            wakeups.tryEmitNext(sessionId);
        }
    }

    public Flux<TimelineEvent<?>> stream(String sessionId, String cursor) {
        return Flux.defer(() -> {
            AtomicLong position = new AtomicLong(parseCursor(cursor));
            Flux<Object> triggers = Flux.merge(
                wakeups.asFlux().filter(sessionId::equals).map(id -> (Object) id),
                Flux.interval(HEARTBEAT)
            ).startWith("initial");

            Flux<TimelineEvent<?>> persisted = triggers.concatMap(tick -> Flux.fromIterable(pull(sessionId, position)));
            Flux<TimelineEvent<?>> deltas = deltaSource.apply(sessionId);
            return Flux.<TimelineEvent<?>>merge(deltas, persisted);
        });
    }

    private List<TimelineEvent<?>> pull(String sessionId, AtomicLong position) {
        List<TimelineEvent<?>> out = new ArrayList<>();
        long current = position.get();
        while (true) {
            List<SessionStore.CursorEvent> batch = store.eventsAfter(sessionId, current, BATCH_SIZE);
            if (batch.isEmpty()) break;
            for (SessionStore.CursorEvent item : batch) {
                TimelineEvent<?> view = TimelineProjector.toView(item.event(), String.valueOf(item.cursor()));
                if (view != null) out.add(view);
                current = item.cursor();
            }
            position.set(current);
            if (batch.size() < BATCH_SIZE) break;
        }
        return out;
    }

    private long parseCursor(String cursor) {
        if (cursor == null || cursor.isBlank()) return 0L;
        try {
            return Long.parseLong(cursor);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("无效的 stream 游标: " + cursor, error);
        }
    }
}
