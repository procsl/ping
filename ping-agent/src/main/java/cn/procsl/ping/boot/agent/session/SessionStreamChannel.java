package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.concurrent.locks.ReentrantLock;

final class SessionStreamChannel {

    private static final int DEFAULT_BUFFER_SIZE = 256;

    private final Sinks.Many<SessionStreamEvent> sink;
    private final ReentrantLock lock = new ReentrantLock();

    SessionStreamChannel() {
        this(DEFAULT_BUFFER_SIZE);
    }

    SessionStreamChannel(int bufferSize) {
        if (bufferSize <= 0) {
            throw new IllegalArgumentException("bufferSize 必须大于 0");
        }
        this.sink = Sinks.many().multicast().onBackpressureBuffer(bufferSize, false);
    }

    void publish(SessionStreamEvent event) {
        if (event == null) {
            throw new IllegalArgumentException("event 不能为空");
        }
        this.lock.lock();
        try {
            Sinks.EmitResult result = this.sink.tryEmitNext(event);
            if (result.isFailure()) {
                throw new IllegalStateException("通道消息推送失败: " + result);
            }
        } finally {
            this.lock.unlock();
        }
    }

    Flux<SessionStreamEvent> stream() {
        return this.sink.asFlux();
    }

    void close() {
        this.lock.lock();
        try {
            this.sink.tryEmitComplete();
        } finally {
            this.lock.unlock();
        }
    }

    int subscriberCount() {
        return this.sink.currentSubscriberCount();
    }
}
