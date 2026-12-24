package cn.procsl.ping.boot.ai.core;

import lombok.extern.slf4j.Slf4j;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionService;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;

import java.util.Objects;

/** 启动时中断上次进程遗留的运行中回合。 */
@Slf4j
@Component
public class AgentRecovery implements ApplicationRunner {

    private static final String AGENT_METADATA = "agent";
    private static final String AGENT_METADATA_VALUE = "true";

    private final SessionService sessions;
    private final TurnService turns;

    public AgentRecovery(SessionService sessions, TurnService turns) {
        this.sessions = Objects.requireNonNull(sessions, "sessionService 不能为空");
        this.turns = Objects.requireNonNull(turns, "turnService 不能为空");
    }

    @Override
    public void run(ApplicationArguments args) {
        recover();
    }

    public int recover() {
        int recovered = 0;
        for (Session session : sessions.findByMetadata(AGENT_METADATA, AGENT_METADATA_VALUE)) {
            if (turns.status(session.id()).isRunning()) {
                turns.stop(session.id(), "应用重启，运行已中断");
                recovered++;
            }
        }
        if (recovered > 0) {
            log.info("已中断 {} 个遗留运行中的 Agent 回合", recovered);
        }
        return recovered;
    }
}
