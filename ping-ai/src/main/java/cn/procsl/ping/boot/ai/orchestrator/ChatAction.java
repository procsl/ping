package cn.procsl.ping.boot.ai.orchestrator;

/**
 * 状态机产出的<b>动作指令</b>（2026-11-27 状态机重构，sealed）。
 *
 * <p>状态机 on(event) 只算"做什么"（纯数据转变），
 * {@link ChatRuntime} 顺序执行动作（副作用：发帧/落库/订阅模型/执行工具/闹钟）——
 * 与 Redux/Elm 的 action 模型同构，状态机因此可脱离线程单测。</p>
 */
public sealed interface ChatAction {

    /** 装载上下文：loadHistory + buildOptions 填入 state（快 IO，执行器做） */
    record LoadContext(Long userOrderId) implements ChatAction {
    }

    /** 开一轮：round 检查/递增、插 running 行、发占位帧、订阅模型流 */
    record StartRound() implements ChatAction {
    }

    /** 终态落定（无 tool_calls）：落库 + 推终态帧 + done + 复位 */
    record FinishRound(ChatOrchestrator.StreamResult result) implements ChatAction {
    }

    /** 落定失败轮次（error/stopped）：标 incomplete + 推 error/done + 复位 */
    record FailRound(ChatOrchestrator.StreamResult result) implements ChatAction {
    }

    /** 中间消息落定（含 tool_calls），随后由状态机追加工具动作 */
    record CommitAssistantWithTools(ChatOrchestrator.StreamResult result) implements ChatAction {
    }

    /** 执行第 toolIndex 个普通工具（同步执行，完成后派发 ToolFinished） */
    record RunTool(ChatOrchestrator.AccToolCall call) implements ChatAction {
    }

    /** 排队回执（Q20：position 从 1 开始） */
    record Enqueue(int position) implements ChatAction {
    }

    /** 推 ask 帧（问题给前端）+ 设闹钟 */
    record PushAsk(String askFrameId, String question) implements ChatAction {
    }

    /** 取消 ask 闹钟 */
    record CancelAskTimer() implements ChatAction {
    }

    /** 正常收尾：推 done(stopReason) + 复位 + 续排队（执行器统一处理） */
    record End(String stopReason) implements ChatAction {
    }

    /** ask_user 的回答落库（TOOL 消息）+ tool_end 帧，使历史可回看问答 */
    record PersistAskAnswer(String toolCallId, String question, String answer) implements ChatAction {
    }

    /** 停止：取消在飞订阅 + 推 done(stopped) + 复位 + 续排队 */
    record Abort() implements ChatAction {
    }
}
