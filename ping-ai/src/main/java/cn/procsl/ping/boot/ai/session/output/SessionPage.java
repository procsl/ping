package cn.procsl.ping.boot.ai.session.output;

import java.util.List;

public record SessionPage(long total, List<SessionSnapshot> items) {
    public SessionPage {
        items = items == null ? List.of() : List.copyOf(items);
    }
}
