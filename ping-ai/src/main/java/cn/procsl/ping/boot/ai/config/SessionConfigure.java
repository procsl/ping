package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.domain.JpaSessionRepository;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.SessionService;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Duration;

/** Session 存储配置：使用 JPA 持久化会话与事件。 */
@Configuration
public class SessionConfigure {

    @Bean
    public SessionService sessionService(JpaSessionRepository sessionRepository) {
        return DefaultSessionService.builder()
            .sessionRepository(sessionRepository)
            .defaultTimeToLive(Duration.ofDays(30))
            .build();
    }
}
