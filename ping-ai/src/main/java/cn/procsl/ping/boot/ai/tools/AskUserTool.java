package cn.procsl.ping.boot.ai.tools;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

/**
 * 向用户提问工具（2026-11-27，流程编排式实现）。
 *
 * <p><b>不在工具内阻塞</b>：工具循环（ChatOrchestrator.runTools）识别到本工具名时
 * 走<b>挂起流程</b>——推送 ask 帧给前端、保存恢复点、暂停调用大模型（不占线程）；
 * 用户 answer 帧到达后补齐工具结果，<b>等本轮所有工具调用都有结果再继续调用大模型</b>，
 * 恢复执行主循环。本组件仅提供工具声明（模型 schema 选择用），方法体为防御兜底。</p>
 */
@Component
public class AskUserTool {

    /**
     * 工具名（工具循环按此识别并挂起流程）
     */
    public static final String NAME = "ask_user";

    /**
     * 挂起等待回答上限（分钟，超时自动续跑）
     */
    public static final long ANSWER_TIMEOUT_MINUTES = 5;

    @Tool(name = NAME,
        description = "向用户提问并等待用户回答。适用于需要用户决策、确认偏好、补充信息"
            + "或让用户选择方案的场景；question 应一次问清。返回用户的回答文本，"
            + "若用户跳过或超时会返回相应说明，此时请自行合理决策继续。")
    public String askUser(String question) {
        // 正常流程由工具循环拦截挂起，不会执行到这里；此为防御兜底
        return "错误：ask_user 应由对话流程挂起等待用户回答，未预期直接执行。问题：" + question;
    }
}
