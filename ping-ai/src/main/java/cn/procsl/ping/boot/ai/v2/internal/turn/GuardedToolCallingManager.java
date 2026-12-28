package cn.procsl.ping.boot.ai.v2.internal.turn;

import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.permission.PermissionEffect;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

final class GuardedToolCallingManager implements ToolCallingManager {

    private static final String DENIED_MESSAGE = "权限策略拒绝执行该工具调用";

    private final ToolCallingManager delegate;
    private final ToolPermissionPolicy policy;
    private final Consumer<TurnExecutor.Signal> signals;
    private final Set<String> emittedToolCalls = ConcurrentHashMap.newKeySet();

    GuardedToolCallingManager(ToolCallingManager delegate, ToolPermissionPolicy policy,
                              Consumer<TurnExecutor.Signal> signals) {
        this.delegate = delegate;
        this.policy = policy;
        this.signals = signals;
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public org.springframework.ai.model.tool.ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        return execute(prompt, chatResponse, null);
    }

    @Override
    public org.springframework.ai.model.tool.ToolExecutionResult executeToolCalls(Prompt prompt,
                                                                                  ChatResponse chatResponse,
                                                                                  ToolCallDecisions decisions) {
        return execute(prompt, chatResponse, decisions);
    }

    private org.springframework.ai.model.tool.ToolExecutionResult execute(Prompt prompt, ChatResponse chatResponse,
                                                                          ToolCallDecisions decisions) {
        AssistantMessage assistant = assistantOf(chatResponse);
        if (assistant == null) {
            return decisions == null ? delegate.executeToolCalls(prompt, chatResponse)
                : delegate.executeToolCalls(prompt, chatResponse, decisions);
        }

        List<AssistantMessage.ToolCall> calls = assistant.getToolCalls();
        ToolResponseMessage.ToolResponse[] merged = new ToolResponseMessage.ToolResponse[calls.size()];
        List<Integer> validIndices = new ArrayList<>();
        List<AssistantMessage.ToolCall> validCalls = new ArrayList<>();
        List<String> originalKeys = ToolCallDecisions.toolCallKeys(assistant);

        for (int i = 0; i < calls.size(); i++) {
            AssistantMessage.ToolCall call = calls.get(i);
            String key = call.id() != null ? call.id() : originalKeys.get(i);
            if (emittedToolCalls.add(key)) {
                signals.accept(TurnExecutor.Signal.toolCall(call.id(), call.name(), call.arguments()));
            }
            if (policy.effectOf(call.name(), call.arguments(), null) == PermissionEffect.DENY) {
                merged[i] = new ToolResponseMessage.ToolResponse(call.id(), call.name(), DENIED_MESSAGE);
            } else {
                validIndices.add(i);
                validCalls.add(call);
            }
        }

        org.springframework.ai.model.tool.ToolExecutionResult subResult = null;
        if (!validIndices.isEmpty()) {
            AssistantMessage execAssistant = assistant.mutate().toolCalls(validCalls).build();
            ChatResponse execResponse = new ChatResponse(List.of(new Generation(execAssistant)));
            if (decisions == null) {
                subResult = delegate.executeToolCalls(prompt, execResponse);
            } else {
                List<String> execKeys = ToolCallDecisions.toolCallKeys(execAssistant);
                List<ToolCallDecision> filtered = new ArrayList<>();
                for (int j = 0; j < validIndices.size(); j++) {
                    String originalKey = originalKeys.get(validIndices.get(j));
                    ToolCallDecision decision = decisions.decisionOn(originalKey);
                    if (decision == null) decision = decisions.decisionOn(execKeys.get(j));
                    filtered.add(decision != null
                        ? new ToolCallDecision(execKeys.get(j), decision.allowed(), decision.message())
                        : ToolCallDecision.deny(execKeys.get(j), "缺少对应工具决定"));
                }
                subResult = delegate.executeToolCalls(prompt, execResponse, new ToolCallDecisions(filtered));
            }
            List<ToolResponseMessage.ToolResponse> responses = responsesOf(subResult);
            for (int j = 0; j < validIndices.size() && j < responses.size(); j++) {
                merged[validIndices.get(j)] = responses.get(j);
            }
        }

        List<ToolResponseMessage.ToolResponse> finalResponses = new ArrayList<>(calls.size());
        for (int i = 0; i < merged.length; i++) {
            AssistantMessage.ToolCall call = calls.get(i);
            ToolResponseMessage.ToolResponse response = merged[i] != null ? merged[i]
                : new ToolResponseMessage.ToolResponse(call.id(), call.name(), "工具未返回执行结果");
            finalResponses.add(response);
            String output = response.responseData() == null ? "" : response.responseData();
            signals.accept(TurnExecutor.Signal.toolResult(response.id(), response.name(),
                ToolErrors.strip(output), ToolErrors.isError(output)));
        }

        ToolResponseMessage toolResponseMessage = ToolResponseMessage.builder().responses(finalResponses).build();
        boolean returnDirect = subResult != null && subResult.returnDirect() && validIndices.size() == calls.size();
        if (subResult == null) {
            List<Message> history = new ArrayList<>(prompt.getInstructions());
            history.add(assistant);
            history.add(toolResponseMessage);
            return org.springframework.ai.model.tool.ToolExecutionResult.builder()
                .conversationHistory(history).returnDirect(false).build();
        }
        List<Message> history = new ArrayList<>(subResult.conversationHistory());
        for (int i = history.size() - 2; i >= 0; i--) {
            if (history.get(i) instanceof AssistantMessage) {
                history.set(i, assistant);
                break;
            }
        }
        if (!history.isEmpty() && history.get(history.size() - 1) instanceof ToolResponseMessage) {
            history.set(history.size() - 1, toolResponseMessage);
        } else {
            history.add(toolResponseMessage);
        }
        return org.springframework.ai.model.tool.ToolExecutionResult.builder()
            .conversationHistory(history).returnDirect(returnDirect).build();
    }

    private static AssistantMessage assistantOf(ChatResponse response) {
        if (response == null) return null;
        for (Generation generation : response.getResults()) {
            if (generation.getOutput() != null && !generation.getOutput().getToolCalls().isEmpty()) {
                return generation.getOutput();
            }
        }
        return null;
    }

    private static List<ToolResponseMessage.ToolResponse> responsesOf(
        org.springframework.ai.model.tool.ToolExecutionResult result) {
        if (result == null || result.conversationHistory().isEmpty()) return List.of();
        Message last = result.conversationHistory().get(result.conversationHistory().size() - 1);
        return last instanceof ToolResponseMessage toolResponse ? toolResponse.getResponses() : List.of();
    }
}
