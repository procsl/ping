package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.model.ChatResponse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 将 Spring AI 响应转换为 llm.* 协议事件。 */
final class LlmEvents {

    static final String TEXT_DELTA = "llm.text.delta";
    static final String REASONING_DELTA = "llm.reasoning.delta";
    static final String TOOL_CALL = "llm.tool_call";
    static final String TOOL_RESULT = "llm.tool_result";
    static final String USAGE = "llm.usage";
    static final String DONE = "llm.done";
    static final String ERROR = "llm.error";

    private static final String PROMPT_TOKENS = "prompt_tokens";
    private static final String COMPLETION_TOKENS = "completion_tokens";
    private static final String TOTAL_TOKENS = "total_tokens";

    private LlmEvents() {
    }

    static List<AgentEvent> fromResponse(ChatResponse response) {
        if (response == null || response.getResult() == null
            || response.getResult().getOutput() == null) {
            return List.of();
        }
        AssistantMessage output = response.getResult().getOutput();
        List<AgentEvent> events = new ArrayList<>();
        for (MessagePart part : output.getParts()) {
            if (part instanceof TextPart text
                && text.text() != null && !text.text().isEmpty()) {
                events.add(textDelta(text.text()));
            } else if (part instanceof ReasoningPart reasoning
                && reasoning.text() != null && !reasoning.text().isEmpty()) {
                events.add(reasoningDelta(reasoning.text()));
            }
        }
        for (AssistantMessage.ToolCall call : output.getToolCalls()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("id", call.id() == null ? "" : call.id());
            payload.put("name", call.name() == null ? "" : call.name());
            payload.put("arguments", call.arguments() == null ? "" : call.arguments());
            events.add(AgentEvent.of(TOOL_CALL, payload));
        }
        AgentEvent usage = usage(response);
        if (usage != null) {
            events.add(usage);
        }
        return events;
    }

    static AgentEvent toolResult(ToolResponseMessage.ToolResponse response) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", response.id() == null ? "" : response.id());
        payload.put("name", response.name() == null ? "" : response.name());
        payload.put("result", response.responseData() == null ? "" : response.responseData());
        payload.put("is_error", false);
        return AgentEvent.of(TOOL_RESULT, payload);
    }

    static AgentEvent usage(ChatResponse response) {
        if (response == null || response.getMetadata() == null
            || response.getMetadata().getUsage() == null) {
            return null;
        }
        org.springframework.ai.chat.metadata.Usage source = response.getMetadata().getUsage();
        int prompt = source.getPromptTokens() == null ? 0 : source.getPromptTokens();
        int completion = source.getCompletionTokens() == null ? 0 : source.getCompletionTokens();
        int total = source.getTotalTokens() == null ? 0 : source.getTotalTokens();
        if (prompt == 0 && completion == 0 && total == 0) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(PROMPT_TOKENS, prompt);
        payload.put(COMPLETION_TOKENS, completion);
        payload.put(TOTAL_TOKENS, total);
        return AgentEvent.of(USAGE, payload);
    }

    static AgentEvent textDelta(String text) {
        return AgentEvent.of(TEXT_DELTA, Map.of("text", text));
    }

    static AgentEvent reasoningDelta(String text) {
        return AgentEvent.of(REASONING_DELTA, Map.of("text", text));
    }

    static AgentEvent done() {
        return AgentEvent.of(DONE, Map.of("reason", "stop"));
    }

    static AgentEvent error(Throwable error) {
        Throwable cause = rootCause(error);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", cause == null ? "AGENT_ERROR" : cause.getClass().getSimpleName());
        payload.put("message", cause == null || cause.getMessage() == null
            ? "未知错误" : cause.getMessage());
        return AgentEvent.of(ERROR, payload);
    }

    private static Throwable rootCause(Throwable error) {
        Throwable current = error;
        while (current != null && current.getCause() != null
            && current.getMessage() != null
            && current.getMessage().equals("Stream processing failed")) {
            current = current.getCause();
        }
        return current;
    }
}
