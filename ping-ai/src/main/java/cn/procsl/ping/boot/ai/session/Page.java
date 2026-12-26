package cn.procsl.ping.boot.ai.session;

import org.springframework.ai.session.Session;

import java.util.List;

public record Page(long total, List<Session> items) {
}
