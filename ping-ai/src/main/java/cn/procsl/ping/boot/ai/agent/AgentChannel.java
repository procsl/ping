package cn.procsl.ping.boot.ai.agent;

import cn.procsl.ping.boot.ai.agent.run.Command;
import com.fasterxml.jackson.annotation.JsonProperty;
import cn.procsl.ping.boot.ai.channel.ChannelMapping;
import cn.procsl.ping.boot.ai.channel.ChannelPathVariable;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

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
        ChatRequest request
    ) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session_id 不能为空");
        }
        if (request == null || request.text() == null || request.text().isBlank()) {
            throw new IllegalArgumentException("text 不能为空");
        }
        return agent.handle(Command.sendMessage(sessionId, request.text(), null, null));
    }

    @ChannelMapping(value = "/v1/ai/sessions/{session_id}/approvals/{approval_id}", method = "POST")
    public Flux<AgentService.AgentEvent> approve(
        @ChannelPathVariable("session_id") String sessionId,
        @ChannelPathVariable("approval_id") String approvalId,
        ApprovalRequest request
    ) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new IllegalArgumentException("session_id 不能为空");
        }
        if (approvalId == null || approvalId.isBlank()) {
            throw new IllegalArgumentException("approval_id 不能为空");
        }
        if (request == null) {
            throw new IllegalArgumentException("request 不能为空");
        }
        AgentService.ToolDecision decision = request.approve()
            ? AgentService.ToolDecision.approve(request.message())
            : AgentService.ToolDecision.deny(request.message());
        return agent.handle(Command.submitDecision(
            sessionId, approvalId, request.toolCallId(), decision, null, null));
    }

    public record ChatRequest(String text) {
    }

    public record ApprovalRequest(
        boolean approve,
        String message,
        @JsonProperty("tool_call_id") String toolCallId
    ) {
    }
}
