package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.domain.StoredSessionEvent;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;

final class SessionStreamBroker {

    private static final int SUBSCRIBER_BUFFER = 1024;
    private static final int DEFAULT_REPLAY_LIMIT = 500;

    private final ConcurrentHashMap<String, SessionStream> streams = new ConcurrentHashMap<>();
    private final SessionRepositoryAdapter sessionRepository;

    SessionStreamBroker(SessionRepositoryAdapter sessionRepository) {
        this.sessionRepository = sessionRepository;
    }

    void publishCommitted(SessionCommittedEvent committed) {
        SessionStreamEvent event = SessionEventProjector.project(committed.seq(), committed.event());
        if (event == null) {
            return;
        }
        this.publish(committed.sessionId(), event);
    }

    void publishEphemeral(String sessionId, SessionStreamEvent event) {
        this.publish(sessionId, event);
    }

    void publish(String sessionId, SessionStreamEvent event) {
        if (event == null) {
            return;
        }
        SessionStream stream = this.streams.get(sessionId);
        if (stream == null) {
            return;
        }
        stream.publish(event);
    }

    Flux<SessionStreamEvent> subscribe(String sessionId) {
        return Flux.defer(() -> {
            SessionStream stream = this.streams.computeIfAbsent(sessionId, id -> new SessionStream());
            SessionSubscriber subscriber = new SessionSubscriber();
            stream.add(subscriber);
            return subscriber.asFlux().doFinally(signal -> {
                stream.remove(subscriber);
                this.removeIfEmpty(sessionId, stream);
            });
        });
    }

    Flux<SessionStreamEvent> subscribe(String sessionId, long afterSeq) {
        return this.subscribe(sessionId, afterSeq, DEFAULT_REPLAY_LIMIT);
    }

    Flux<SessionStreamEvent> subscribe(String sessionId, long afterSeq, int limit) {
        return Flux.defer(() -> {
            SessionStream stream = this.streams.computeIfAbsent(sessionId, id -> new SessionStream());
            SessionSubscriber subscriber = new SessionSubscriber();
            stream.lock();
            try {
                List<StoredSessionEvent> rows = this.sessionRepository.findRowsAfter(sessionId, afterSeq, limit);
                stream.addLocked(subscriber);
                for (StoredSessionEvent row : rows) {
                    SessionStreamEvent event = SessionEventProjector.project(
                        row.getSeq(), this.sessionRepository.toEvent(row));
                    if (event != null) {
                        subscriber.emit(event);
                    }
                }
            } finally {
                stream.unlock();
            }
            return subscriber.asFlux().doFinally(signal -> {
                stream.remove(subscriber);
                this.removeIfEmpty(sessionId, stream);
            });
        });
    }

    void close(String sessionId) {
        SessionStream stream = this.streams.remove(sessionId);
        if (stream != null) {
            stream.close();
        }
    }

    void closeAll() {
        this.streams.keySet().forEach(this::close);
    }

    private void removeIfEmpty(String sessionId, SessionStream stream) {
        if (stream.isEmpty()) {
            this.streams.remove(sessionId, stream);
        }
    }

    private static final class SessionStream {

        private final ReentrantLock lock = new ReentrantLock();
        private final Set<SessionSubscriber> subscribers = new CopyOnWriteArraySet<>();

        void lock() {
            this.lock.lock();
        }

        void unlock() {
            this.lock.unlock();
        }

        void add(SessionSubscriber subscriber) {
            this.lock.lock();
            try {
                this.subscribers.add(subscriber);
            } finally {
                this.lock.unlock();
            }
        }

        void addLocked(SessionSubscriber subscriber) {
            this.subscribers.add(subscriber);
        }

        void remove(SessionSubscriber subscriber) {
            this.subscribers.remove(subscriber);
        }

        boolean isEmpty() {
            return this.subscribers.isEmpty();
        }

        void publish(SessionStreamEvent event) {
            this.lock.lock();
            try {
                List<SessionSubscriber> failed = new ArrayList<>();
                for (SessionSubscriber subscriber : this.subscribers) {
                    if (!subscriber.emit(event)) {
                        failed.add(subscriber);
                    }
                }
                for (SessionSubscriber subscriber : failed) {
                    this.subscribers.remove(subscriber);
                    subscriber.fail(new IllegalStateException("STREAM_OVERFLOW"));
                }
            } finally {
                this.lock.unlock();
            }
        }

        void close() {
            this.lock.lock();
            try {
                for (SessionSubscriber subscriber : this.subscribers) {
                    subscriber.complete();
                }
                this.subscribers.clear();
            } finally {
                this.lock.unlock();
            }
        }
    }

    private static final class SessionSubscriber {

        private final AtomicBoolean closed = new AtomicBoolean();
        private final Sinks.Many<SessionStreamEvent> sink =
            Sinks.many().unicast().onBackpressureBuffer(new ArrayBlockingQueue<>(SUBSCRIBER_BUFFER));

        boolean emit(SessionStreamEvent event) {
            if (this.closed.get()) {
                return false;
            }
            Sinks.EmitResult result = this.sink.tryEmitNext(event);
            if (result.isFailure()) {
                this.closed.set(true);
                return false;
            }
            return true;
        }

        void complete() {
            if (this.closed.compareAndSet(false, true)) {
                this.sink.tryEmitComplete();
            }
        }

        void fail(Throwable error) {
            if (this.closed.compareAndSet(false, true)) {
                this.sink.tryEmitError(error);
            }
        }

        Flux<SessionStreamEvent> asFlux() {
            return this.sink.asFlux();
        }
    }
}
