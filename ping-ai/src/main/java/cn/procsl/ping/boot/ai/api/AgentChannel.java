package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.channel.ChannelMapping;
import cn.procsl.ping.boot.ai.channel.ChannelPathVariable;
import cn.procsl.ping.boot.ai.channel.ChannelRequester;
import cn.procsl.ping.boot.ai.core.AgentEvent;
import cn.procsl.ping.boot.ai.core.AgentSessionService;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;

import java.util.LinkedHashMap;
import java.util.Map;

/** Agent 通道接口：流式发送消息、取消执行。 */
@Component
public class AgentChannel {

    private static final String APPROVAL_PATH = "/v1/ai/client/approvals";

    private final AgentSessionService sessions;

    public AgentChannel(AgentSessionService sessions) {
        this.sessions = sessions;
    }

    @ChannelMapping(value = "/v1/ai/sessions/{session_id}/messages", method = "POST")
    public Flux<AgentEvent> send(@ChannelPathVariable("session_id") String sessionId,
                                   ChatRequest request, ChannelRequester requester) {
        if (request == null || request.text() == null || request.text().isBlank()) {
            throw new IllegalArgumentException("text 不能为空");
        }
        AgentSessionService.ToolConfirmation confirmation =
            (toolCallId, name, arguments) -> confirm(requester, toolCallId, name, arguments);
        return sessions.chat(sessionId, request.text(), confirmation);
    }

    @ChannelMapping(value = "/v1/ai/sessions/{session_id}/cancel", method = "POST")
    public void cancel(@ChannelPathVariable("session_id") String sessionId) {
        sessions.cancel(sessionId);
    }

    private static AgentSessionService.ToolDecision confirm(ChannelRequester requester,
                                                       String toolCallId, String name,
                                                       String arguments) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("tool_call_id", toolCallId);
        body.put("name", name);
        body.put("arguments", arguments);
        JsonNode response = requester.request("POST", APPROVAL_PATH, body);
        String action = response.path("action").asString("");
        String message = response.path("message").asString("");
        return new AgentSessionService.ToolDecision(toolCallId, "approve".equals(action), message);
    }

    public record ChatRequest(String text) {
    }
}
