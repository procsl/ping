package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.channel.ChannelMapping;
import cn.procsl.ping.boot.ai.channel.ChannelPathVariable;
import cn.procsl.ping.boot.ai.channel.ChannelRequester;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.Map;

/** 前端通过 channel 调用的 Agent 接口，path 与 REST 保持一致。 */
@Component
public class AgentChannel {

    private final AgentService agent;

    public AgentChannel(AgentService agent) {
        this.agent = agent;
    }

    @ChannelMapping(value = "/v1/ai/sessions/{session_id}/messages", method = "POST")
    public Flux<AgentService.AgentEvent> chat(
        @ChannelPathVariable("session_id") String sessionId,
        ChatRequest request,
        ChannelRequester requester
    ) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session_id 不能为空");
        }
        if (request == null || request.text() == null || request.text().isBlank()) {
            throw new IllegalArgumentException("text 不能为空");
        }

        return agent.stream(sessionId, request.text(), (toolCallId, name, arguments) -> {
            tools.jackson.databind.JsonNode answer = requester.request(
                "POST", "/v1/ai/client/approvals",
                Map.of(
                    "tool_call_id", toolCallId,
                    "name", name,
                    "arguments", arguments));
            String action = answer.path("action").asString("deny");
            String message = answer.path("message").asString("");
            boolean approved = "approve".equalsIgnoreCase(action)
                || "approved".equalsIgnoreCase(action);
            return new AgentService.ToolDecision(approved, message);
        });
    }

    public record ChatRequest(String text) {
    }
}
