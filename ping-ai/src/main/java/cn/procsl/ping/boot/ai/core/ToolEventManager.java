package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.List;
import java.util.Objects;

/** 实时发出工具调用与结果事件的工具执行包装器。 */
final class ToolEventManager implements ToolCallingManager {

    private final ToolCallingManager delegate;
    private final Sinks.Many<StreamEvent> events;

    ToolEventManager(ToolCallingManager delegate, Sinks.Many<StreamEvent> events) {
        this.delegate = Objects.requireNonNull(delegate, "delegate 不能为空");
        this.events = Objects.requireNonNull(events, "events 不能为空");
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        emitCalls(chatResponse);
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse);
        emitResults(result);
        return result;
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse,
                                                ToolCallDecisions decisions) {
        ToolExecutionResult result = delegate.executeToolCalls(prompt, chatResponse, decisions);
        emitResults(result);
        return result;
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
                emit(EventMapper.toolCall(call));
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
            emit(EventMapper.toolResult(part));
        }
    }

    private void emit(StreamEvent event) {
        events.emitNext(event, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
    }
}
