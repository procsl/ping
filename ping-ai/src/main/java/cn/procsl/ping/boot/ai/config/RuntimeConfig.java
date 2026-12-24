package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.core.ToolErrors;
import cn.procsl.ping.boot.ai.domain.JpaSessionRepository;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.execution.ToolExecutionExceptionProcessor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;
import java.util.Objects;

/** 运行时的会话存储、回合服务、工具确认策略与异常处理配置。 */
@Configuration
public class RuntimeConfig {

    @Bean
    public SessionService sessionService(JpaSessionRepository sessionRepository) {
        return DefaultSessionService.builder()
            .sessionRepository(sessionRepository)
            .defaultTimeToLive(Duration.ofDays(30))
            .build();
    }

    @Bean
    public TurnService turnService(SessionService sessions) {
        return new TurnService(Objects.requireNonNull(sessions, "sessionService 不能为空"));
    }

    @Bean
    public ToolCallConfirmationPolicy agentToolConfirmationPolicy() {
        return (toolCall, toolMetadata) -> true;
    }

    @Bean
    public ToolExecutionExceptionProcessor toolExecutionExceptionProcessor() {
        return ToolErrors::format;
    }
}
