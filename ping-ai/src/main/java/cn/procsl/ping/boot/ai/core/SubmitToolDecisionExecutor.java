package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** 提交工具审批：执行工具调用，落库工具结果，再流式续写模型回复。 */
final class SubmitToolDecisionExecutor implements StateMachine.Executor<AgentService.Result> {

    private final ChatModel chatModel;
    private final SessionService sessionService;
    private final ToolCallingManager tools;

    SubmitToolDecisionExecutor(ChatModel chatModel, SessionService sessionService,
                               ToolCallingManager tools) {
        this.chatModel = Objects.requireNonNull(chatModel, "chatModel 不能为空");
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService 不能为空");
        this.tools = Objects.requireNonNull(tools, "tools 不能为空");
    }

    @Override
    public AgentService.Result execute(StateMachine.State current, StateMachine.State input) {
        AgentService.SubmitToolDecision command = (AgentService.SubmitToolDecision) input;
        String sessionId = command.sessionId();
        List<Message> messages = sessionService.findMessages(sessionId);
        AssistantMessage pending = pending(messages);
        if (pending == null) {
            throw new IllegalStateException("没有待审批的工具调用: " + sessionId);
        }

        ToolCallDecision[] decisions = pending.getToolCalls().stream()
            .map(call -> command.approved()
                ? ToolCallDecision.allow(call.id())
                : ToolCallDecision.deny(call.id()))
            .toArray(ToolCallDecision[]::new);
        ToolExecutionResult result = tools.executeToolCalls(
            new Prompt(messages),
            new ChatResponse(List.of(new Generation(pending))),
            ToolCallDecisions.of(decisions));

        List<Message> history = result.conversationHistory();
        history.stream()
            .filter(message -> message.getMessageType() == MessageType.TOOL)
            .forEach(message -> sessionService.appendMessage(sessionId, message));

        AtomicReference<ChatResponse> last = new AtomicReference<>();
        Flux<ChatResponse> reply = new MessageAggregator()
            .aggregate(chatModel.stream(new Prompt(history)), last::set)
            .doOnComplete(() -> reply(sessionId, last.get()))
            .doOnError(error -> sessionService.saveState(sessionId, new AgentState("FAILED")));
        return new AgentService.AgentResult(reply);
    }

    private static AssistantMessage pending(List<Message> messages) {
        for (int index = messages.size() - 1; index >= 0; index--) {
            if (messages.get(index) instanceof AssistantMessage assistant
                && assistant.hasToolCalls()) {
                return assistant;
            }
        }
        return null;
    }

    private void reply(String sessionId, ChatResponse response) {
        AssistantMessage message = response == null || response.getResult() == null
            ? null : response.getResult().getOutput();
        if (message == null) {
            sessionService.saveState(sessionId, new AgentState("FAILED"));
            return;
        }
        sessionService.appendReply(sessionId, message);
    }
}
