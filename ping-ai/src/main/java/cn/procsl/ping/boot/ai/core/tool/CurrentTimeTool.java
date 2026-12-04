package cn.procsl.ping.boot.ai.core.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@Component
public class CurrentTimeTool {

    @Tool(name = "getCurrentTime", description = "获取服务器当前日期时间，格式 yyyy-MM-dd HH:mm:ss")
    public String getCurrentTime() {
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        System.err.println("[tool] getCurrentTime -> " + now);
        return now;
    }
}
