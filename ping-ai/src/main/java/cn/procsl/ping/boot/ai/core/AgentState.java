package cn.procsl.ping.boot.ai.core;

import lombok.Data;

@Data
public class AgentState implements StateMachine.State {

    private final String state;

    @Override
    public String type() {
        return state;
    }
}
