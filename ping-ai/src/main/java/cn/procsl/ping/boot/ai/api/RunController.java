package cn.procsl.ping.boot.ai.api;
import cn.procsl.ping.boot.ai.session.SessionManager;

import cn.procsl.ping.boot.ai.run.AgentRunService;
import cn.procsl.ping.boot.ai.run.AgentRunService.RunCommand;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/** 非交互运行入口：与 Web 模式共用 SessionManager 与权限管线，仅编排方式不同。 */
@RestController
@RequestMapping("/v1/ai/runs")
public class RunController {

    private final AgentRunService runs;

    public RunController(AgentRunService runs) {
        this.runs = runs;
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE)
    public AgentRunService.RunResult run(@RequestBody(required = false) RunRequest body) {
        return runs.runBlocking(toCommand(body), null);
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.APPLICATION_NDJSON_VALUE)
    public Flux<StreamEvent> streamNdjson(@RequestBody(required = false) RunRequest body) {
        return runs.runStream(toCommand(body));
    }

    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE,
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<StreamEvent>> streamSse(@RequestBody(required = false) RunRequest body) {
        return runs.runStream(toCommand(body))
            .map(event -> ServerSentEvent.<StreamEvent>builder(event)
                .event(event.type())
                .build());
    }

    private static cn.procsl.ping.boot.ai.run.AgentRunService.RunCommand toCommand(RunRequest body) {
        return body == null ? emptyCommand() : body.toCommand();
    }

    private static cn.procsl.ping.boot.ai.run.AgentRunService.RunCommand emptyCommand() {
        return new RunCommand(
            null, null, null, null, null, null, null, null, null, null, null, null, null);
    }
}
