package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.Mapping;
import cn.procsl.ping.boot.ai.run.AgentRunService;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

@Component
public class RunChannel {

    private final AgentRunService runs;

    public RunChannel(AgentRunService runs) {
        this.runs = runs;
    }

    @Mapping(value = "/v1/ai/runs", method = "POST")
    public Flux<StreamEvent> streamRun(RunRequest request) {
        AgentRunService.RunCommand command = request == null
            ? new AgentRunService.RunCommand(
                null, null, null, null, null, null, null, null, null, null, null, null, null)
            : request.toCommand();
        return runs.runStream(command);
    }
}
