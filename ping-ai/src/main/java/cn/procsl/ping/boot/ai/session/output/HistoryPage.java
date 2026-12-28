package cn.procsl.ping.boot.ai.session.output;

import java.util.List;

public record HistoryPage(List<TimelineEvent<?>> items, String firstCursor, String lastCursor, boolean hasMore) {

    public HistoryPage {
        items = items == null ? List.of() : List.copyOf(items);
        if (items.isEmpty()) {
            firstCursor = null;
            lastCursor = null;
        }
    }
}
