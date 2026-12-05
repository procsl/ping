package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.agent.RunService;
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
    private RunService runService;

    @Autowired
    private SessionService sessionService;

    @Test
    @DisplayName("Session 与 RunService 能正常装配")
    void contextLoads() {
        assertNotNull(runService);
        assertNotNull(sessionService);
    }
}
