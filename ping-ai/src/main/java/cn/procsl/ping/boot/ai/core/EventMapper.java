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
        AssistantMessage output = output(response);
        if (output == null) {
            return List.of();
        }
        List<StreamEvent> events = new ArrayList<>();
        appendDeltas(output, events);
        appendToolCalls(output, events);
        appendUsage(response, events);
        return events;
    }

    private static AssistantMessage output(ChatResponse response) {
        if (response == null) {
            return null;
        }
        Generation result = response.getResult();
        if (result == null) {
            return null;
        }
        return result.getOutput();
    }

    private static void appendDeltas(AssistantMessage output, List<StreamEvent> events) {
        for (MessagePart part : output.getParts()) {
            StreamEvent event = delta(part);
            if (event != null) {
                events.add(event);
            }
        }
    }

    private static StreamEvent delta(MessagePart part) {
        if (part instanceof TextPart text) {
            return textDeltaOrNull(text.text());
        }
        if (part instanceof ReasoningPart reasoning) {
            return reasoningDeltaOrNull(reasoning.text());
        }
        return null;
    }

    private static StreamEvent textDeltaOrNull(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return textDelta(value);
    }

    private static StreamEvent reasoningDeltaOrNull(String value) {
        if (value == null || value.isEmpty()) {
            return null;
        }
        return reasoningDelta(value);
    }

    private static void appendToolCalls(AssistantMessage output, List<StreamEvent> events) {
        for (AssistantMessage.ToolCall call : output.getToolCalls()) {
            events.add(toolCall(call));
        }
    }

    static StreamEvent toolCall(AssistantMessage.ToolCall call) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", nullToEmpty(call.id()));
        payload.put("name", nullToEmpty(call.name()));
        payload.put("arguments", nullToEmpty(call.arguments()));
        return StreamEvent.of(TOOL_CALL, payload);
    }

    private static void appendUsage(ChatResponse response, List<StreamEvent> events) {
        StreamEvent usage = usage(response);
        if (usage != null) {
            events.add(usage);
        }
    }

    static StreamEvent toolResult(ToolResultPart part) {
        var response = part.toToolResponse();
        String result = nullToEmpty(response.responseData());
        boolean resultError = ToolErrors.isError(result);
        if (resultError) {
            result = ToolErrors.strip(result);
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("id", nullToEmpty(response.id()));
        payload.put("name", nullToEmpty(response.name()));
        payload.put("result", result);
        payload.put("is_error", part.isError() || resultError);
        return StreamEvent.of(TOOL_RESULT, payload);
    }

    static StreamEvent usage(ChatResponse response) {
        var source = usageSource(response);
        if (source == null) {
            return null;
        }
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

    private static org.springframework.ai.chat.metadata.Usage usageSource(ChatResponse response) {
        if (response == null) {
            return null;
        }
        var metadata = response.getMetadata();
        return metadata.getUsage();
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
        return StreamEvent.of(DONE, Map.of("reason", normalizeReason(finishReason)));
    }

    private static String normalizeReason(String finishReason) {
        if (finishReason == null || finishReason.isBlank()) {
            return "stop";
        }
        String reason = finishReason.toLowerCase(Locale.ROOT);
        return "end_turn".equals(reason) ? "stop" : reason;
    }

    static StreamEvent error(Throwable error) {
        Throwable cause = rootCause(error);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("code", "AGENT_ERROR");
        payload.put("message", errorMessage(cause));
        return StreamEvent.of(ERROR, payload);
    }

    private static String errorMessage(Throwable error) {
        if (error == null || error.getMessage() == null) {
            return "未知错误";
        }
        return error.getMessage();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static int token(Integer value) {
        return value == null ? 0 : value;
    }

    private static Throwable rootCause(Throwable error) {
        Throwable current = error;
        while (current != null && hasGenericMessage(current)
            && current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        return current;
    }

    private static boolean hasGenericMessage(Throwable error) {
        String message = error.getMessage();
        return message == null || message.isBlank()
            || message.endsWith("Stream processing failed")
            || message.endsWith("Request failed");
    }
}
