package cn.procsl.ping.boot.ai.orchestrator;

/**
 * 对话状态机的相位（2026-11-27 状态机重构）。
 *
 * <p>状态是数据、事件是动力：每个相位表示"正在等待哪类事件"。
 * 除 CALLING_MODEL 的在飞订阅、定时闹钟外，任何相位都不占用线程——
 * WAITING_ANSWER 就是一条躺在内存里的记录。</p>
 */
public enum ChatPhase {

    /** 空闲：无进行中请求（排队消息在此之外挂 pending 数据） */
    IDLE,

    /** 装载上下文（瞬时） */
    LOADING,

    /** 等待模型流（订阅已发出，回调驱动） */
    CALLING_MODEL,

    /** 执行工具中（事件处理器瞬时动作） */
    EXECUTING_TOOLS,

    /** 等用户回答 ask_user（零占用，闹钟兜底） */
    WAITING_ANSWER,

    /** 已停止（终态，清理后回 IDLE） */
    STOPPED
}
