package cn.procsl.ping.boot.ai.core.tool;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

/** 需要用户输入的工具：模型调用后暂停，等待前端提交 tool_input。 */
@Component
public class AskUserTool {

    @Tool(name = "askUser", description = "向用户提问并等待用户回答", requiresConfirmation = true)
    public String askUser(String question) {
        // 正常流程不会执行到这里：RunService 会暂停并把用户输入作为工具结果。
        return "等待用户输入：" + question;
    }
}
