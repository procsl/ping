package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;

/** 测试用工具提供者。 */
public final class TestToolProvider {

    private TestToolProvider() {
    }

    public static ToolCallbackProvider provider() {
        return ToolCallbackProvider.from(ToolCallbacks.from(new SampleTool()));
    }

    public static final class SampleTool {

        @Tool(name = "sampleTool", description = "测试工具", requiresConfirmation = true)
        public String sampleTool() {
            return "ok";
        }
    }
}
