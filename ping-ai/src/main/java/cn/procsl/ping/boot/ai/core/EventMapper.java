package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 将 Spring AI 响应转换为 llm.* 协议事件。 */
final class EventMapper {

    static final String TEXT_DELTA = "llm.text.delta";
    static final String REASONING_DELTA = "llm.reasoning.delta";
    static final String TOOL_CALL = "llm.tool_call";
    static final String TOOL_RESULT = "llm.tool_result";
    static final String APPROVAL_REQUIRED = "llm.approval_required";
    static final String USAGE = "llm.usage";
    static final String DONE = "llm.done";
    static final String ERROR = "llm.error";

    private static final String PROMPT_TOKENS = "prompt_tokens";
    private static final String COMPLETION_TOKENS = "completion_tokens";
    private static final String TOTAL_TOKENS = "total_tokens";

    private EventMapper() {
    }

    static List<StreamEvent> fromResponse(ChatResponse response) {
        if (response == null) {
            return List.of();
        }
        Generation result = response.getResult();
        if (result == null) {
            return List.of();
        }
        AssistantMessage output = result.getOutput();
        if (output == null) {
            return List.of();
        }
        List<StreamEvent> events = new ArrayList<>();
        for (MessagePart part : output.getParts()) {
            if (part instanceof TextPart text) {
                String value = text.text();
                if (value != null && !value.isEmpty()) {
                    events.add(textDelta(value));
                }
            } else if (part instanceof ReasoningPart reasoning) {
                String value = reasoning.text();
                if (value != null && !value.isEmpty()) {
                    events.add(reasoningDelta(value));
                }
            }
        }
        for (AssistantMessage.ToolCall call : output.getToolCalls()) {
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("id", call.id() == null ? "" : call.id());
            payload.put("name", call.name() == null ? "" : call.name());
            payload.put("arguments", call.arguments() == null ? "" : call.arguments());
            events.add(StreamEvent.of(TOOL_CALL, payload));
        }
        StreamEvent usage = usage(response);
        if (usage != null) {
            events.add(usage);
        }
        return events;
    }

    static StreamEvent toolResult(ToolResultPart part) {
        var response = part.toToolResponse();
        String result = response.responseData() == null ? "" : response.responseData();
        boolean error = part.isError() || ToolErrors.isError(result);
        if (ToolErrors.isError(result)) {
            result = ToolErrors.strip(result);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", response.id() == null ? "" : response.id());
        payload.put("name", response.name() == null ? "" : response.name());
        payload.put("result", result);
        payload.put("is_error", error);
        return StreamEvent.of(TOOL_RESULT, payload);
    }

    static StreamEvent usage(ChatResponse response) {
        if (response == null || response.getMetadata() == null
            || response.getMetadata().getUsage() == null) {
            return null;
        }
        org.springframework.ai.chat.metadata.Usage source = response.getMetadata().getUsage();
        int prompt = token(source.getPromptTokens());
        int completion = token(source.getCompletionTokens());
        int total = token(source.getTotalTokens());
        if (prompt == 0 && completion == 0 && total == 0) {
            return null;
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put(PROMPT_TOKENS, prompt);
        payload.put(COMPLETION_TOKENS, completion);
        payload.put(TOTAL_TOKENS, total);
        return StreamEvent.of(USAGE, payload);
    }

    static StreamEvent textDelta(String text) {
        return StreamEvent.of(TEXT_DELTA, Map.of("text", text));
    }

    static StreamEvent reasoningDelta(String text) {
        return StreamEvent.of(REASONING_DELTA, Map.of("text", text));
    }

    static StreamEvent done() {
        return done("stop");
    }

    static StreamEvent done(String finishReason) {
        String reason = finishReason == null || finishReason.isBlank()
            ? "stop" : finishReason.toLowerCase(Locale.ROOT);
        if ("end_turn".equals(reason)) {
            reason = "stop";
        }
        return StreamEvent.of(DONE, Map.of("reason", reason));
    }

    static StreamEvent error(Throwable error) {
        Throwable cause = rootCause(error);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", "AGENT_ERROR");
        payload.put("message", cause == null || cause.getMessage() == null
            ? "未知错误" : cause.getMessage());
        return StreamEvent.of(ERROR, payload);
    }

    private static int token(Integer value) {
        return value == null ? 0 : value;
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
