package cn.procsl.ping.boot.ai.agent;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.atomic.AtomicInteger;

/** 获取服务器当前时间。第一版唯一工具。 */
@Component
public class CurrentTimeTool {

    private static final DateTimeFormatter FORMAT =
        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final AtomicInteger calls = new AtomicInteger();

    @Tool(name = "getCurrentTime", description = "获取服务器当前日期时间，格式 yyyy-MM-dd HH:mm:ss")
    public String getCurrentTime() {
        calls.incrementAndGet();
        return LocalDateTime.now().format(FORMAT);
    }

    int calls() {
        return calls.get();
    }

    void reset() {
        calls.set(0);
    }
}
