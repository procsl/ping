package cn.procsl.ping.boot.ai.v2.internal.runtime;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class SessionRegistry {

    private final Map<String, SessionSlot> slots = new ConcurrentHashMap<>();

    SessionSlot slot(String sessionId) {
        return slots.computeIfAbsent(sessionId, id -> new SessionSlot());
    }

    void closeAll() {
        for (SessionSlot slot : slots.values()) {
            slot.lock.lock();
            try {
                if (slot.active != null) {
                    slot.active.cancelled.set(true);
                    slot.active.cancellation.tryEmitEmpty();
                }
                slot.closeSlot();
            } finally {
                slot.lock.unlock();
            }
        }
        slots.clear();
    }
}
