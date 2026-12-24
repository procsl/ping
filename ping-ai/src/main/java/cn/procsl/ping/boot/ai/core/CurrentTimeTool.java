package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.tool.annotation.Tool;

import java.time.Instant;

/** 内置工具：当前时间。 */
public class CurrentTimeTool {

    @Tool(description = "获取当前时间（ISO-8601）", requiresConfirmation = true)
    public String getCurrentTime() {
        return Instant.now().toString();
    }
}
