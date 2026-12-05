package cn.procsl.ping.boot.ai.agent;

import org.springframework.ai.chat.messages.AssistantMessage;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 生成 assistant-ui 可直接消费的 ThreadAssistantMessageLike JSON。 */
final class MessagePayloads {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private MessagePayloads() {
    }

    static Map<String, Object> message(
        String id,
        String text,
        String reasoning,
        List<AssistantMessage.ToolCall> toolCalls,
        Map<String, String> results,
        String statusType,
        String reason
    ) {
        Map<String, Object> message = new LinkedHashMap<>();
        message.put("id", id);
        message.put("role", "assistant");
        message.put("content", content(text, reasoning, toolCalls, results));
        message.put("status", status(statusType, reason));
        message.put("createdAt", Instant.now().toString());
        return message;
    }

    static Map<String, Object> message(
        AssistantMessage message,
        Map<String, String> results,
        String statusType,
        String reason
    ) {
        return message(
            java.util.UUID.randomUUID().toString(),
            message.getText(),
            reasoningText(message),
            message.getToolCalls(),
            results,
            statusType,
            reason
        );
    }

    static List<Map<String, Object>> toolCalls(List<AssistantMessage.ToolCall> calls) {
        List<Map<String, Object>> parts = new ArrayList<>();
        for (AssistantMessage.ToolCall call : calls) {
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("type", "tool-call");
            part.put("toolCallId", call.id());
            part.put("toolName", call.name());
            part.put("args", parseArgs(call.arguments()));
            part.put("argsText", call.arguments());
            parts.add(part);
        }
        return parts;
    }

    static Map<String, Object> toolResult(String toolCallId, String result, boolean error) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("toolCallId", toolCallId);
        data.put("result", result);
        data.put("isError", error);
        return data;
    }

    private static List<Map<String, Object>> content(
        String text,
        String reasoning,
        List<AssistantMessage.ToolCall> toolCalls,
        Map<String, String> results
    ) {
        List<Map<String, Object>> parts = new ArrayList<>();
        if (reasoning != null && !reasoning.isBlank()) {
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("type", "reasoning");
            part.put("text", reasoning);
            parts.add(part);
        }
        if (text != null && !text.isBlank()) {
            Map<String, Object> part = new LinkedHashMap<>();
            part.put("type", "text");
            part.put("text", text);
            parts.add(part);
        }
        if (toolCalls != null) {
            for (AssistantMessage.ToolCall call : toolCalls) {
                Map<String, Object> part = new LinkedHashMap<>();
                part.put("type", "tool-call");
                part.put("toolCallId", call.id());
                part.put("toolName", call.name());
                part.put("args", parseArgs(call.arguments()));
                part.put("argsText", call.arguments());
                String result = results == null ? null : results.get(call.id());
                if (result != null) {
                    part.put("result", result);
                    part.put("isError", false);
                }
                parts.add(part);
            }
        }
        return parts;
    }

    private static Map<String, Object> status(String type, String reason) {
        Map<String, Object> status = new LinkedHashMap<>();
        status.put("type", type);
        if (reason != null) {
            status.put("reason", reason);
        }
        return status;
    }

    private static String reasoningText(AssistantMessage message) {
        if (message.getReasoning().isEmpty()) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        message.getReasoning().forEach(part -> text.append(part.text()));
        return text.toString();
    }

    private static Object parseArgs(String args) {
        if (args == null || args.isBlank()) {
            return Map.of();
        }
        try {
            JsonNode node = JSON.readTree(args);
            return node;
        } catch (RuntimeException ex) {
            return Map.of();
        }
    }
}
