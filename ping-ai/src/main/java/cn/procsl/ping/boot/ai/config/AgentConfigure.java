package cn.procsl.ping.boot.ai.config;

import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.session.SessionService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Objects;

/** Agent 运行所需的 Spring AI 会话、工具确认策略与回合服务。 */
@Configuration
public class AgentConfigure {

    @Bean
    public TurnService turnService(SessionService sessions) {
        return new TurnService(Objects.requireNonNull(sessions, "sessionService 不能为空"));
    }

    @Bean
    public ToolCallConfirmationPolicy agentToolConfirmationPolicy() {
        return (toolCall, toolMetadata) -> true;
    }
}
