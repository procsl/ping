package cn.procsl.ping.boot.agent.session.value;

import java.util.List;

public record SessionHistoryPage(List<SessionStreamEvent> items, long total, boolean hasMore) {

    public SessionHistoryPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
