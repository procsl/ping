package cn.procsl.ping.boot.ai.orchestrator;

/**
 * 推动对话状态机转变的<b>全部事件</b>（2026-11-27 状态机重构，sealed）。
 *
 * <p>事件源：WS 入站帧（UserMessage/Answer/Stop）、模型流回调（ModelResult）、
 * 工具执行完成（ToolFinished）、定时闹钟（AskTimeout）。
 * 事件到达 = 一次状态转变；处理器跑完即结束，无任何驻留。</p>
 */
public sealed interface ChatEvent {

    /** 用户消息（chat 帧；IDLE 之外到达则进排队数据） */
    record UserMessage(Long userOrderId) implements ChatEvent {
    }

    /** 模型流完成（订阅回调聚合后派发；error/stopped 也走这里） */
    record ModelResult(ChatOrchestrator.StreamResult result) implements ChatEvent {
    }

    /** 单个工具执行完成（结果入列，与 Answer 走同一段续走逻辑） */
    record ToolFinished(ChatOrchestrator.AccToolCall call, String output, boolean success) implements ChatEvent {
    }

    /** 用户回答 ask_user（answer 帧） */
    record Answer(String askFrameId, String text) implements ChatEvent {
    }

    /** ask 等待超时（闹钟） */
    record AskTimeout(String askFrameId) implements ChatEvent {
    }

    /** 用户停止（stop 帧） */
    record Stop() implements ChatEvent {
    }
}
