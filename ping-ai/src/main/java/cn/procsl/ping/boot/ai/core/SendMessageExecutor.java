package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.MessageAggregator;
import org.springframework.ai.chat.prompt.Prompt;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

/** 发送消息：落库用户消息，流式调用模型，结束后落库回复与状态。 */
final class SendMessageExecutor implements StateMachine.Executor<AgentService.Result> {

    private final ChatModel chatModel;
    private final SessionService sessionService;

    SendMessageExecutor(ChatModel chatModel, SessionService sessionService) {
        this.chatModel = Objects.requireNonNull(chatModel, "chatModel 不能为空");
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService 不能为空");
    }

    @Override
    public AgentService.Result execute(StateMachine.State current, StateMachine.State input) {
        AgentService.SendMessage command = (AgentService.SendMessage) input;
        String sessionId = command.sessionId();
        sessionService.appendMessage(sessionId, new UserMessage(command.text()));
        List<Message> messages = sessionService.findMessages(sessionId);

        AtomicReference<ChatResponse> last = new AtomicReference<>();
        Flux<ChatResponse> reply = new MessageAggregator()
            .aggregate(chatModel.stream(new Prompt(messages)), last::set)
            .doOnComplete(() -> reply(sessionId, last.get()))
            .doOnError(error -> sessionService.saveState(sessionId, new AgentState("FAILED")));
        return new AgentService.AgentResult(reply);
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
