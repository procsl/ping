package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.Agent;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** 对话入口：SSE 流式输出。 */
@RestController
@RequestMapping
@RequiredArgsConstructor
public class SessionController {

    private final Agent agent;

    /**
     * @param sessionId 会话（命名空间）
     * @param historyId 可选；指定则加载该历史继续对话，不传则新建
     * @param question  本轮问题（text/plain）
     */
    @PostMapping(value = "/v1/ai/sessions/{sessionId}", consumes = MediaType.TEXT_PLAIN_VALUE,
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> chat(@PathVariable long sessionId,
                                              @RequestParam(required = false) Long historyId,
                                              @RequestBody String question) {
        try {
            Agent.Reply reply = agent.chat(sessionId, historyId, question);
            return Flux.fromIterable(reply.chunks())
                .map(text -> ServerSentEvent.builder(text).build())
                .concatWith(Mono.fromSupplier(() -> ServerSentEvent
                    .builder("{\"history_id\":" + reply.historyId() + "}")
                    .event("history")
                    .build()));
        } catch (RuntimeException ex) {
            return Flux.just(ServerSentEvent.builder(ex.getMessage()).event("error").build());
        }
    }
}
