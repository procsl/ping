package cn.procsl.ping.boot.ai.agent;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;

import java.util.List;

/** 暂停时保存的服务端状态，恢复时必须使用这里保存的 prompt/reply，不能信任客户端。 */
record PausedState(
    Prompt prompt,
    ChatResponse response,
    List<AssistantMessage.ToolCall> toolCalls,
    List<String> awaiting,
    PauseReason reason
) {
}
