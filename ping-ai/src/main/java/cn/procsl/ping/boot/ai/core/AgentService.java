package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.model.tool.ToolCallingManager;
import reactor.core.publisher.Flux;

import java.util.Objects;

public class AgentService {

    private final StateMachine<Result> stateMachine;

    public AgentService(ChatModel chatModel, AgentSessionService sessionService,
                        ToolCallingManager toolCallingManager) {
        Objects.requireNonNull(chatModel, "chatModel 不能为空");
        Objects.requireNonNull(sessionService, "sessionService 不能为空");
        Objects.requireNonNull(toolCallingManager, "toolCallingManager 不能为空");
        this.stateMachine = createStateMachine(chatModel, sessionService, toolCallingManager);
    }

    public Result handle(Command command) {
        return stateMachine.handle(command);
    }

    private StateMachine<Result> createStateMachine(ChatModel chatModel,
                                                    AgentSessionService sessionService,
                                                    ToolCallingManager toolCallingManager) {
        return new StateMachine<Result>()
            .loader(input -> ((Command) input).toState())
            .on("IDLE", "on_send_message", new SendMessageExecutor(chatModel, sessionService))
            .on("WAITING_TOOL_APPROVAL", "on_submit_tool_decision",
                new SubmitToolDecisionExecutor(chatModel, sessionService, toolCallingManager))
            .on("RUNNING", "on_cancel", new CancelExecutor(sessionService));
    }

    public interface Command extends StateMachine.State {

        String sessionId();

        AgentState toState();
    }

    public interface Result {

        Flux<ChatResponse> stream();
    }

    public record AgentResult(Flux<ChatResponse> stream) implements Result {
    }

    public record SendMessage(String sessionId, AgentState state, String text)
        implements Command {

        @Override
        public String type() {
            return "on_send_message";
        }

        @Override
        public AgentState toState() {
            return state;
        }
    }

    public record SubmitToolDecision(String sessionId, AgentState state, boolean approved)
        implements Command {

        @Override
        public String type() {
            return "on_submit_tool_decision";
        }

        @Override
        public AgentState toState() {
            return state;
        }
    }

    public record Cancel(String sessionId, AgentState state) implements Command {

        @Override
        public String type() {
            return "on_cancel";
        }

        @Override
        public AgentState toState() {
            return state;
        }
    }
}
