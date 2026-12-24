package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 观察当前暂停回合的工具结果并转换为 Agent 事件。 */
final class ToolResultObserver implements BaseAdvisor {

    private static final int ORDER = SessionMemoryAdvisor.DEFAULT_ORDER + 200;

    private final List<AssistantMessage.ToolCall> pendingCalls;
    private final Queue<AgentEvent> events;
    private final Set<Integer> emitted = ConcurrentHashMap.newKeySet();

    ToolResultObserver(List<AssistantMessage.ToolCall> pendingCalls, Queue<AgentEvent> events) {
        this.pendingCalls = List.copyOf(Objects.requireNonNull(pendingCalls, "pendingCalls 不能为空"));
        this.events = Objects.requireNonNull(events, "events 不能为空");
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        List<ToolResponseMessage.ToolResponse> responses = responses(request);
        for (int index = 0; index < pendingCalls.size(); index++) {
            if (emitted.contains(index)) {
                continue;
            }
            ToolResponseMessage.ToolResponse response = find(pendingCalls.get(index), responses);
            if (response != null) {
                emitted.add(index);
                events.add(LlmEvents.toolResult(response));
            }
        }
        return request;
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    private static List<ToolResponseMessage.ToolResponse> responses(ChatClientRequest request) {
        List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
        for (Message message : request.prompt().getInstructions()) {
            if (message instanceof ToolResponseMessage toolResponse) {
                responses.addAll(toolResponse.getResponses());
            }
        }
        return responses;
    }

    private static ToolResponseMessage.ToolResponse find(AssistantMessage.ToolCall call,
                                                         List<ToolResponseMessage.ToolResponse> responses) {
        for (ToolResponseMessage.ToolResponse response : responses) {
            if (call.id() != null && !call.id().isBlank()) {
                if (call.id().equals(response.id())) {
                    return response;
                }
                continue;
            }
            if (Objects.equals(call.name(), response.name())
                && (response.id() == null || response.id().isBlank())) {
                return response;
            }
        }
        return null;
    }
}
