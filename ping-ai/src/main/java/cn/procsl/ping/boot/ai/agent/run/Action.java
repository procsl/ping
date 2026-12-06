package cn.procsl.ping.boot.ai.agent.run;

/** 单入口接收的动作。 */
public enum Action {

    /** 发送新消息（仅在当前无 active run 时允许）。 */
    SEND_MESSAGE,

    /** 提交工具审批决策（批准/拒绝）。 */
    SUBMIT_TOOL_DECISION,

    /** 取消当前 run。 */
    CANCEL_RUN,

    /** 同步当前状态（只读）。 */
    SYNC
}
