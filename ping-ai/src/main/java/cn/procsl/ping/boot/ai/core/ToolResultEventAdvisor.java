package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;

import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** 将当前暂停回合的工具结果匹配并转换为流事件。 */
final class ToolResultEventAdvisor implements BaseAdvisor {

    private static final int ORDER = SessionMemoryAdvisor.DEFAULT_ORDER + 200;

    private final List<AssistantMessage.ToolCall> pendingCalls;
    private final Queue<StreamEvent> events;
    private final Set<Integer> emittedCalls = ConcurrentHashMap.newKeySet();
    private final Set<Integer> matchedResults = ConcurrentHashMap.newKeySet();

    ToolResultEventAdvisor(List<AssistantMessage.ToolCall> pendingCalls, Queue<StreamEvent> events) {
        this.pendingCalls = List.copyOf(Objects.requireNonNull(pendingCalls, "pendingCalls 不能为空"));
        this.events = Objects.requireNonNull(events, "events 不能为空");
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        List<ToolResultPart> results = latestResults(request);
        for (int index = 0; index < pendingCalls.size(); index++) {
            emitResult(index, results);
        }
        return request;
    }

    private void emitResult(int index, List<ToolResultPart> results) {
        if (emittedCalls.contains(index)) {
            return;
        }
        AssistantMessage.ToolCall call = pendingCalls.get(index);
        int resultIndex = matchResult(index, call, results);
        if (resultIndex < 0) {
            return;
        }
        emittedCalls.add(index);
        matchedResults.add(resultIndex);
        events.add(EventMapper.toolResult(results.get(resultIndex)));
    }

    private int matchResult(int index, AssistantMessage.ToolCall call,
                            List<ToolResultPart> results) {
        int resultIndex = matchByOrder(index, call, results);
        if (resultIndex >= 0) {
            return resultIndex;
        }
        return matchById(call, results);
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    private List<ToolResultPart> latestResults(ChatClientRequest request) {
        ToolResponseMessage latest = null;
        for (Message message : request.prompt().getInstructions()) {
            if (message instanceof ToolResponseMessage toolResponse) {
                latest = toolResponse;
            }
        }
        return latest == null ? List.of() : latest.getResults();
    }

    private int matchByOrder(int index, AssistantMessage.ToolCall call,
                             List<ToolResultPart> results) {
        if (index >= results.size() || matchedResults.contains(index)) {
            return -1;
        }
        return matches(call, results.get(index)) ? index : -1;
    }

    private int matchById(AssistantMessage.ToolCall call, List<ToolResultPart> results) {
        for (int index = results.size() - 1; index >= 0; index--) {
            if (matchedResults.contains(index)) {
                continue;
            }
            if (matches(call, results.get(index))) {
                return index;
            }
        }
        return -1;
    }

    private static boolean matches(AssistantMessage.ToolCall call, ToolResultPart result) {
        String callId = call.id();
        String resultId = result.id();
        if (callId != null && !callId.isBlank()) {
            return callId.equals(resultId);
        }
        return Objects.equals(call.name(), result.name())
            && (resultId == null || resultId.isBlank());
    }
}
