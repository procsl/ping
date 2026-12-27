package cn.procsl.ping.boot.ai.api.dto;

import cn.procsl.ping.boot.ai.api.dto.SessionDtos.ChatRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.CreateSessionRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.PermissionRuleInput;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.session.SendMessageCommand;
import cn.procsl.ping.boot.ai.session.SessionCreateCommand;
import cn.procsl.ping.boot.ai.session.SessionUpdateCommand;
import tools.jackson.databind.JsonNode;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SessionApiParser {

    private SessionApiParser() {
    }

    public static SessionUpdateCommand toUpdateCommand(JsonNode body) {
        if (body != null && !body.isObject()) {
            throw new IllegalArgumentException("请求体必须是 JSON 对象");
        }
        Set<String> provided = new HashSet<>();
        if (body != null) {
            if (body.has("title")) provided.add("title");
            if (body.has("agent_id")) provided.add("agentId");
            if (body.has("model_id")) provided.add("modelId");
            if (body.has("model_name")) provided.add("modelName");
            if (body.has("reasoning_effort")) provided.add("reasoningEffort");
            if (body.has("tool_confirmations")) provided.add("toolConfirmations");
            if (body.has("archived")) provided.add("archived");
        }
        JsonNode confirmationsNode = body == null ? null : body.get("tool_confirmations");
        return new SessionUpdateCommand(
            provided,
            textValue(body, "title"),
            longValue(body == null ? null : body.get("agent_id")),
            longValue(body == null ? null : body.get("model_id")),
            textValue(body, "model_name"),
            textValue(body, "reasoning_effort"),
            confirmations(confirmationsNode),
            archivedValue(body == null ? null : body.get("archived")),
            body != null && body.path("cancel").asBoolean(false),
            indexValue(body),
            body != null && body.path("generate_title").asBoolean(false));
    }

    public static SessionCreateCommand toCreateCommand(CreateSessionRequest body) {
        if (body == null) {
            return new SessionCreateCommand(null, null, null, null, null, null, null, null, null);
        }
        List<PermissionRule> rules = null;
        if (body.permissionRules() != null) {
            rules = body.permissionRules().stream().map(item -> {
                if (item == null) {
                    throw new IllegalArgumentException("权限规则不能为空");
                }
                return item.toDomain();
            }).toList();
        }
        return new SessionCreateCommand(body.title(), body.agentId(), body.toolConfirmations(),
            body.modelId(), body.modelName(), body.reasoningEffort(),
            body.sourceSessionId(), body.userMessageIndex(), rules, null);
    }

    public static SendMessageCommand toSendCommand(ChatRequest request) {
        if (request == null) {
            return null;
        }
        SendMessageCommand.Approval approval = request.approval() == null ? null
            : new SendMessageCommand.Approval(request.approval().questionId(),
                request.approval().decisions());
        return new SendMessageCommand(request.text(), request.fileIds(), request.modelFileIds(),
            request.delivery(), request.first(), approval, request.clientMessageId());
    }

    private static Map<String, Boolean> confirmations(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isObject()) {
            throw new IllegalArgumentException("tool_confirmations 必须是对象或 null");
        }
        Map<String, Boolean> result = new LinkedHashMap<>();
        node.properties().forEach(entry -> {
            JsonNode value = entry.getValue();
            if (!value.isBoolean()) {
                throw new IllegalArgumentException("tool_confirmations 的值必须是布尔值: " + entry.getKey());
            }
            result.put(entry.getKey(), value.asBoolean());
        });
        return result;
    }

    private static Boolean archivedValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isBoolean()) {
            throw new IllegalArgumentException("archived 必须是布尔值");
        }
        return node.asBoolean();
    }

    private static Integer indexValue(JsonNode body) {
        if (body == null || !body.hasNonNull("user_message_index")) {
            return null;
        }
        JsonNode node = body.get("user_message_index");
        if (node.isInt() || node.isLong()) {
            return node.asInt();
        }
        if (node.isTextual()) {
            try {
                return Integer.parseInt(node.asString().trim());
            } catch (NumberFormatException error) {
                throw new IllegalArgumentException("user_message_index 必须是整数", error);
            }
        }
        throw new IllegalArgumentException("user_message_index 必须是整数");
    }

    private static String textValue(JsonNode body, String field) {
        JsonNode node = body == null ? null : body.get(field);
        return node == null || node.isNull() ? null : node.asString();
    }

    private static Long longValue(JsonNode node) {
        if (node == null || node.isNull()) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        String value = node.asString().trim();
        return value.isEmpty() ? null : Long.valueOf(value);
    }
}
