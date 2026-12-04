package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.Agent;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import tools.jackson.databind.ObjectMapper;

import java.util.Map;

/** 对话入口：SSE 流式输出，历史由 Spring AI Session 管理。 */
@RestController
@RequestMapping
@RequiredArgsConstructor
public class SessionController {

    private final Agent agent;
    private final ObjectMapper objectMapper;

    @PostMapping(value = "/v1/ai/sessions/{sessionId}", consumes = MediaType.TEXT_PLAIN_VALUE,
        produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<String>> chat(@PathVariable String sessionId,
                                              @RequestBody String question) {
        try {
            Agent.Reply reply = agent.chat(sessionId, question);
            return reply.chunks()
                .map(text -> ServerSentEvent.builder(text).build())
                .concatWith(Mono.fromSupplier(() -> ServerSentEvent
                    .builder(objectMapper.writeValueAsString(Map.of("session_id", sessionId)))
                    .event("session")
                    .build()))
                .onErrorResume(ex -> Flux.just(ServerSentEvent
                    .builder(ex.getMessage())
                    .event("error")
                    .build()));
        } catch (RuntimeException ex) {
            return Flux.just(ServerSentEvent.builder(ex.getMessage()).event("error").build());
        }
    }
}
