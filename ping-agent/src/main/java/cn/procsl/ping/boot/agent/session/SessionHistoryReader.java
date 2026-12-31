package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionHistoryPage;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;

import java.util.List;
import java.util.Objects;

final class SessionHistoryReader {

    private final String sessionId;
    private final SessionRepositoryAdapter sessionRepository;

    SessionHistoryReader(String sessionId, SessionRepositoryAdapter sessionRepository) {
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId 不能为空");
        this.sessionRepository = Objects.requireNonNull(sessionRepository, "sessionRepository 不能为空");
    }

    SessionHistoryPage history(int offset, int limit) {
        if (offset < 1) {
            throw new IllegalArgumentException("offset 必须从 1 开始");
        }
        if (limit < 1) {
            throw new IllegalArgumentException("limit 必须大于 0");
        }
        List<SessionStreamEvent> events = this.sessionRepository.findRows(this.sessionId).stream()
            .map(row -> SessionEventProjector.project(row.getSeq(), this.sessionRepository.toEvent(row)))
            .filter(Objects::nonNull)
            .toList();
        long start = offset - 1L;
        int fromIndex = (int) Math.min(start, events.size());
        int toIndex = (int) Math.min(start + limit, events.size());
        return new SessionHistoryPage(events.subList(fromIndex, toIndex), events.size(), toIndex < events.size());
    }
}
