package cn.procsl.ping.boot.ai.core;

import reactor.core.publisher.Flux;

import java.util.Objects;

/** 取消执行：仅把会话状态置为 CANCELLED，不再续写模型。 */
final class CancelExecutor implements StateMachine.Executor<AgentService.Result> {

    private final AgentSessionService sessionService;

    CancelExecutor(AgentSessionService sessionService) {
        this.sessionService = Objects.requireNonNull(sessionService, "sessionService 不能为空");
    }

    @Override
    public AgentService.Result execute(StateMachine.State current, StateMachine.State input) {
        AgentService.Cancel command = (AgentService.Cancel) input;
        sessionService.state(command.sessionId(), new AgentState("CANCELLED"));
        return new AgentService.AgentResult(Flux.empty());
    }
}
