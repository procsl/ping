package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;
import java.util.Objects;
import java.util.Queue;

/** 自动执行工具时补充发出工具调用与结果事件。 */
final class ToolEventManager implements ToolCallingManager {

    private final ToolCallingManager delegate;
    private final Queue<StreamEvent> events;

    ToolEventManager(ToolCallingManager delegate, Queue<StreamEvent> events) {
        this.delegate = Objects.requireNonNull(delegate, "delegate 不能为空");
        this.events = Objects.requireNonNull(events, "events 不能为空");
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse);
        emitCalls(chatResponse);
        emitResults(result);
        return result;
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse,
                                                ToolCallDecisions decisions) {
        return delegate.executeToolCalls(prompt, chatResponse, decisions);
    }

    private void emitCalls(ChatResponse chatResponse) {
        if (chatResponse == null) {
            return;
        }
        for (Generation generation : chatResponse.getResults()) {
            AssistantMessage output = generation.getOutput();
            if (output == null) {
                continue;
            }
            for (AssistantMessage.ToolCall call : output.getToolCalls()) {
                events.add(EventMapper.toolCall(call));
            }
        }
    }

    private void emitResults(ToolExecutionResult result) {
        if (result == null) {
            return;
        }
        List<Message> history = result.conversationHistory();
        if (history == null || history.isEmpty()) {
            return;
        }
        Message last = history.get(history.size() - 1);
        if (!(last instanceof ToolResponseMessage toolResponse)) {
            return;
        }
        for (ToolResultPart part : toolResponse.getResults()) {
            events.add(EventMapper.toolResult(part));
        }
    }
}
