package cn.procsl.ping.boot.agent.session;

import org.springframework.ai.session.SessionEvent;

record SessionCommittedEvent(String sessionId, long seq, String eventId, SessionEvent event) {
}
