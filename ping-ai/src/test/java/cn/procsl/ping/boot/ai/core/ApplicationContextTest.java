package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.agent.AgentService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(classes = AgentApplication.class)
@DisplayName("应用上下文")
class ApplicationContextTest {

    @Autowired
    private AgentService agentService;

    @Autowired
    private SessionService sessionService;

    @Test
    @DisplayName("AgentService 与 Session 能正常装配")
    void contextLoads() {
        assertNotNull(agentService);
        assertNotNull(sessionService);
    }
}
