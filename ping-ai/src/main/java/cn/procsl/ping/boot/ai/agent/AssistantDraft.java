package cn.procsl.ping.boot.ai.agent;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.model.ChatResponse;

import java.util.UUID;

/** 流式文本/思维链的临时累加器。工具调用以最终聚合响应为准。 */
final class AssistantDraft {

    private final String id = UUID.randomUUID().toString();
    private final StringBuilder text = new StringBuilder();
    private final StringBuilder reasoning = new StringBuilder();

    String id() {
        return id;
    }

    String text() {
        return text.toString();
    }

    String reasoning() {
        return reasoning.toString();
    }

    void update(ChatResponse chunk) {
        if (chunk == null || chunk.getResult() == null) {
            return;
        }
        AssistantMessage output = chunk.getResult().getOutput();
        if (output == null) {
            return;
        }
        if (output.getText() != null) {
            text.append(output.getText());
        }
        for (ReasoningPart part : output.getReasoning()) {
            if (part.text() != null) {
                reasoning.append(part.text());
            }
        }
    }
}
