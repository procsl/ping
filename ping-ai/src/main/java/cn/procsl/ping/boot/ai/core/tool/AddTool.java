package cn.procsl.ping.boot.ai.core.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

@Component
public class AddTool {

    @Tool(name = "add", description = "计算两个整数的和")
    public int add(int a, int b) {
        System.err.println("[tool] add(" + a + ", " + b + ")");
        return a + b;
    }
}
