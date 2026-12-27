package cn.procsl.ping.boot.ai.tool;
import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.permission.PermissionEffect;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallLimitExceededException;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 实时发出工具事件并保证每个工具调用都有配对结果的执行包装器。 */
public final class ToolEventManager implements ToolCallingManager {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final ToolCallingManager delegate;
    private final Sinks.Many<StreamEvent> events;
    private final ToolPermissionPolicy permissionPolicy;

    public ToolEventManager(ToolCallingManager delegate, Sinks.Many<StreamEvent> events) {
        this(delegate, events, null);
    }

    public ToolEventManager(ToolCallingManager delegate, Sinks.Many<StreamEvent> events,
                     ToolPermissionPolicy permissionPolicy) {
        this.delegate = Objects.requireNonNull(delegate, "delegate 不能为空");
        this.events = Objects.requireNonNull(events, "events 不能为空");
        this.permissionPolicy = permissionPolicy;
    }

    @Override
    public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
        return delegate.resolveToolDefinitions(chatOptions);
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
        emitCalls(chatResponse);
        ToolExecutionResult result = executeResilient(prompt, chatResponse, null);
        emitResults(result);
        return result;
    }

    @Override
    public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse,
                                                ToolCallDecisions decisions) {
        ToolExecutionResult result = executeResilient(prompt, chatResponse, decisions);
        emitResults(result);
        return result;
    }

    private ToolExecutionResult executeResilient(Prompt prompt, ChatResponse chatResponse,
                                                 ToolCallDecisions decisions) {
        AssistantMessage assistant = toolCallMessage(chatResponse);
        if (assistant == null) {
            return decisions == null
                ? delegate.executeToolCalls(prompt, chatResponse)
                : delegate.executeToolCalls(prompt, chatResponse, decisions);
        }

        List<AssistantMessage.ToolCall> calls = assistant.getToolCalls();
        int size = calls.size();
        ToolResponseMessage.ToolResponse[] merged = new ToolResponseMessage.ToolResponse[size];
        List<Integer> validIndices = new ArrayList<>();
        List<AssistantMessage.ToolCall> validCalls = new ArrayList<>();

        Map<String, ToolCallback> attached = attachedCallbacks(prompt);
        List<String> availableNames = new ArrayList<>();
        if (attached != null) {
            availableNames.addAll(attached.keySet());
        }
        availableNames.sort(String::compareTo);

        for (int i = 0; i < size; i++) {
            AssistantMessage.ToolCall call = calls.get(i);
            String denial = permissionDenial(call);
            String invalidMessage = denial == null
                ? invalidCallReason(call, attached, availableNames) : null;
            if (denial != null) {
                merged[i] = new ToolResponseMessage.ToolResponse(
                    safeId(call), call.name(), denial);
            } else if (invalidMessage != null) {
                merged[i] = new ToolResponseMessage.ToolResponse(
                    safeId(call), call.name(), ToolErrors.PREFIX + invalidMessage);
            } else {
                validIndices.add(i);
                validCalls.add(call);
            }
        }

        if (validIndices.isEmpty()) {
            return assemble(prompt, assistant, merged, false);
        }

        AssistantMessage execAssistant = assistant.mutate().toolCalls(validCalls).build();
        ChatResponse execResponse = new ChatResponse(List.of(new Generation(execAssistant)));
        List<String> execKeys = ToolCallDecisions.toolCallKeys(execAssistant);
        List<String> originalKeys = ToolCallDecisions.toolCallKeys(assistant);
        List<String> validOriginalKeys = new ArrayList<>(validIndices.size());
        for (int index : validIndices) {
            validOriginalKeys.add(originalKeys.get(index));
        }

        ToolExecutionResult execResult = null;
        boolean failedBatch = false;
        try {
            if (decisions == null) {
                execResult = delegate.executeToolCalls(prompt, execResponse);
            } else {
                List<ToolCallDecision> filtered = new ArrayList<>();
                for (int j = 0; j < execKeys.size(); j++) {
                    ToolCallDecision decision = decisions.decisionOn(validOriginalKeys.get(j));
                    if (decision == null) {
                        decision = decisions.decisionOn(execKeys.get(j));
                    }
                    if (decision != null) {
                        filtered.add(new ToolCallDecision(
                            execKeys.get(j), decision.allowed(), decision.message()));
                    } else {
                        filtered.add(ToolCallDecision.deny(execKeys.get(j), "缺少对应工具决定"));
                    }
                }
                execResult = delegate.executeToolCalls(
                    prompt, execResponse, new ToolCallDecisions(filtered));
            }
            List<ToolResponseMessage.ToolResponse> sub = responsesOf(execResult);
            for (int j = 0; j < validIndices.size() && j < sub.size(); j++) {
                merged[validIndices.get(j)] = sub.get(j);
            }
        } catch (ToolCallConfirmationRequiredException pause) {
            throw pause;
        } catch (ToolCallLimitExceededException limit) {
            if (decisions == null) {
                throw limit;
            }
            fillPartialLimit(merged, calls, validIndices, limit);
        } catch (RuntimeException error) {
            failedBatch = true;
            for (int index : validIndices) {
                merged[index] = new ToolResponseMessage.ToolResponse(
                    safeId(calls.get(index)), calls.get(index).name(),
                    ToolErrors.PREFIX + "工具执行失败: " + rootMessage(error));
            }
        }

        for (int i = 0; i < size; i++) {
            if (merged[i] == null) {
                merged[i] = new ToolResponseMessage.ToolResponse(
                    safeId(calls.get(i)), calls.get(i).name(),
                    ToolErrors.PREFIX + "工具未返回执行结果");
            }
        }
        boolean returnDirect = !failedBatch && execResult != null
            && execResult.returnDirect() && validIndices.size() == size;
        return assemble(prompt, assistant, merged, returnDirect);
    }

    private static void fillPartialLimit(ToolResponseMessage.ToolResponse[] merged,
                                         List<AssistantMessage.ToolCall> calls,
                                         List<Integer> validIndices,
                                         ToolCallLimitExceededException limit) {
        List<ToolResponseMessage.ToolResponse> partial =
            responsesOf(limit.getPartialToolExecutionResult());
        for (int j = 0; j < validIndices.size(); j++) {
            AssistantMessage.ToolCall call = calls.get(validIndices.get(j));
            if (j < partial.size()) {
                merged[validIndices.get(j)] = partial.get(j);
            } else {
                merged[validIndices.get(j)] = new ToolResponseMessage.ToolResponse(
                    safeId(call), call.name(), ToolErrors.PREFIX + limit.getMessage());
            }
        }
    }

    private String invalidCallReason(AssistantMessage.ToolCall call,
                                     Map<String, ToolCallback> attached,
                                     List<String> availableNames) {
        String name = call.name();
        if (!StringUtils.hasText(name)) {
            return "工具调用缺少名称 name" + availableHint(availableNames);
        }
        if (attached != null && !attached.containsKey(name)) {
            StringBuilder hint = new StringBuilder("工具不存在或未挂载到当前会话: '")
                .append(name).append("'");
            for (String known : availableNames) {
                if (known.equalsIgnoreCase(name)) {
                    hint.append("（是否指 '").append(known).append("'？）");
                    break;
                }
            }
            return hint + availableHint(availableNames);
        }
        String args = call.arguments();
        if (StringUtils.hasText(args)) {
            try {
                JsonNode node = JSON.readTree(args);
                if (node == null || !node.isObject()) {
                    return "工具参数必须是 JSON 对象，不能是 null/数组/标量（收到: "
                        + abbreviate(args) + "）";
                }
            } catch (RuntimeException error) {
                return "工具参数 JSON 解析失败（若参数内容较长可能被输出上限截断；请缩短 content/command 等参数或拆成多次小步调用后重试）: "
                    + abbreviate(args);
            }
        }
        return null;
    }

    private ToolExecutionResult assemble(Prompt prompt, AssistantMessage assistant,
                                         ToolResponseMessage.ToolResponse[] merged,
                                         boolean returnDirect) {
        ToolResponseMessage toolResponse = ToolResponseMessage.builder()
            .responses(List.of(merged))
            .build();
        List<Message> history = new ArrayList<>(prompt.getInstructions());
        if (!history.isEmpty()
            && history.get(history.size() - 1) instanceof AssistantMessage last
            && last.getToolCalls().equals(assistant.getToolCalls())) {
            history.remove(history.size() - 1);
        }
        history.add(assistant);
        history.add(toolResponse);
        return ToolExecutionResult.builder()
            .conversationHistory(history)
            .returnDirect(returnDirect)
            .build();
    }

    private String permissionDenial(AssistantMessage.ToolCall call) {
        if (permissionPolicy == null) {
            return null;
        }
        PermissionEffect effect = permissionPolicy.effectOf(call.name(), call.arguments(), null);
        if (effect != PermissionEffect.DENY) {
            return null;
        }
        return ToolCallDecision.deny(safeId(call), "权限策略拒绝执行该工具调用（deny 规则命中）")
            .denyMessage();
    }

    private static List<ToolResponseMessage.ToolResponse> responsesOf(ToolExecutionResult result) {
        if (result == null || result.conversationHistory() == null
            || result.conversationHistory().isEmpty()) {
            return List.of();
        }
        Message last = result.conversationHistory().get(result.conversationHistory().size() - 1);
        return last instanceof ToolResponseMessage trm ? trm.getResponses() : List.of();
    }

    private static AssistantMessage toolCallMessage(ChatResponse response) {
        if (response == null || response.getResults() == null) {
            return null;
        }
        for (Generation generation : response.getResults()) {
            AssistantMessage output = generation.getOutput();
            if (output != null && output.hasToolCalls()) {
                return output;
            }
        }
        return null;
    }

    private static Map<String, ToolCallback> attachedCallbacks(Prompt prompt) {
        if (prompt == null || !(prompt.getOptions() instanceof ToolCallingChatOptions options)
            || options.getToolCallbacks() == null) {
            return null;
        }
        Map<String, ToolCallback> byName = new TreeMap<>();
        for (ToolCallback callback : options.getToolCallbacks()) {
            if (callback != null && callback.getToolDefinition() != null
                && StringUtils.hasText(callback.getToolDefinition().name())) {
                byName.putIfAbsent(callback.getToolDefinition().name(), callback);
            }
        }
        return byName;
    }

    private static String availableHint(List<String> availableNames) {
        return availableNames.isEmpty() ? "" : "。可用工具: " + String.join(", ", availableNames);
    }

    private static String abbreviate(String value) {
        String oneLine = value.replace('\n', ' ').replace('\r', ' ');
        return oneLine.length() <= 80 ? oneLine : oneLine.substring(0, 80) + "...";
    }

    private static String safeId(AssistantMessage.ToolCall call) {
        return call.id() == null ? "" : call.id();
    }

    private static String rootMessage(Throwable error) {
        Throwable current = error;
        int depth = 0;
        while (current.getCause() != null && current.getCause() != current && depth < 10) {
            current = current.getCause();
            depth++;
        }
        String message = error.getMessage();
        if (StringUtils.hasText(message) && !message.startsWith("Failed to convert")
            && message.length() < 200) {
            return message;
        }
        String root = current.getMessage();
        return StringUtils.hasText(root) ? root : error.getClass().getSimpleName();
    }

    private void emitCalls(ChatResponse chatResponse) {
        if (chatResponse == null) {
            return;
        }
        for (Generation generation : chatResponse.getResults()) {
            AssistantMessage output = generation.getOutput();
            if (output == null) {
                continue;
            }
            for (AssistantMessage.ToolCall call : output.getToolCalls()) {
                emit(EventMapper.toolCall(call));
            }
        }
    }

    private void emitResults(ToolExecutionResult result) {
        if (result == null) {
            return;
        }
        List<Message> history = result.conversationHistory();
        if (history == null || history.isEmpty()) {
            return;
        }
        Message last = history.get(history.size() - 1);
        if (!(last instanceof ToolResponseMessage toolResponse)) {
            return;
        }
        for (ToolResultPart part : toolResponse.getResults()) {
            emit(EventMapper.toolResult(part));
        }
    }

    private void emit(StreamEvent event) {
        events.emitNext(event, Sinks.EmitFailureHandler.busyLooping(Duration.ofSeconds(1)));
    }
}
