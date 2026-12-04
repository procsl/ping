package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.AgentApplication;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertNotNull;

@SpringBootTest(classes = AgentApplication.class)
@DisplayName("Agent 上下文")
class AgentContextTest {

    @Autowired
    private Agent agent;

    @Autowired
    private SessionService sessionService;

    @Test
    @DisplayName("内存 SessionRepository 与 Agent 能正常装配")
    void contextLoads() {
        assertNotNull(agent);
        assertNotNull(sessionService);
    }
}
