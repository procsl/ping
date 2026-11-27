package cn.procsl.ping.boot.ai.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 内置示例工具（Q10：@Tool 注册机制 + 获取当前时间）
 */
@Component
public class CurrentTimeTool {

    @Tool(name = "getCurrentTime", description = "获取服务器当前日期时间，格式 yyyy-MM-dd HH:mm:ss")
    public String getCurrentTime() {
        return LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
    }
}
