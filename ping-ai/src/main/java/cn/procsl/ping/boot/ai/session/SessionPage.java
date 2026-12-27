package cn.procsl.ping.boot.ai.session;

import java.util.List;

public record SessionPage(long total, List<SessionView> items) {
}
