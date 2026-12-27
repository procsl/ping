package cn.procsl.ping.boot.ai.api.dto;

import cn.procsl.ping.boot.ai.api.dto.SessionDtos.ChatRequest;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos.CreateSessionRequest;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.session.SessionManager.Approval;
import cn.procsl.ping.boot.ai.session.SessionManager.CreateCommand;
import cn.procsl.ping.boot.ai.session.SessionManager.Delivery;
import cn.procsl.ping.boot.ai.session.SessionManager.Field;
import cn.procsl.ping.boot.ai.session.SessionManager.SendCommand;
import cn.procsl.ping.boot.ai.session.SessionManager.UpdateCommand;
import tools.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

public final class SessionApiParser {

    private SessionApiParser() {
    }

    public static UpdateCommand toUpdateCommand(JsonNode body) {
        if (body != null && !body.isObject()) {
            throw new IllegalArgumentException("请求体必须是 JSON 对象");
        }
        if (body != null && body.has("workspace_id")) {
            throw new ServiceException(400, "WORKSPACE_IMMUTABLE", "会话创建后不能切换工作区");
        }
        Set<Field> provided = EnumSet.noneOf(Field.class);
        if (body != null) {
            if (body.has("title")) provided.add(Field.TITLE);
            if (body.has("agent_id")) provided.add(Field.AGENT_ID);
            if (body.has("model_id")) provided.add(Field.MODEL_ID);
            if (body.has("model_name")) provided.add(Field.MODEL_NAME);
            if (body.has("reasoning_effort")) provided.add(Field.REASONING_EFFORT);
            if (body.has("tool_confirmations")) provided.add(Field.TOOL_CONFIRMATIONS);
            if (body.has("archived")) provided.add(Field.ARCHIVED);
            if (body.has("permission_rules")) provided.add(Field.PERMISSION_RULES);
        }
        return new UpdateCommand(
            provided,
            textValue(body, "title"),
            longValue(body == null ? null : body.get("agent_id")),
            longValue(body == null ? null : body.get("model_id")),
            textValue(body, "model_name"),
            textValue(body, "reasoning_effort"),
            confirmations(body == null ? null : body.get("tool_confirmations")),
            archivedValue(body == null ? null : body.get("archived")),
            permissionRules(body),
            body != null && body.path("cancel").asBoolean(false),
            indexValue(body),
            body != null && body.path("generate_title").asBoolean(false));
    }

    public static CreateCommand toCreateCommand(CreateSessionRequest body) {
        if (body == null) {
            return CreateCommand.empty();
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
        return new CreateCommand(body.title(), body.agentId(), body.toolConfirmations(),
            body.modelId(), body.modelName(), body.reasoningEffort(),
            body.sourceSessionId(), body.userMessageIndex(), rules, null, body.workspaceId());
    }

    public static SendCommand toSendCommand(ChatRequest request) {
        if (request == null) {
            return SendCommand.empty();
        }
        Approval approval = request.approval() == null ? null
            : new Approval(request.approval().questionId(), request.approval().decisions());
        return new SendCommand(request.text(), request.fileIds(), request.modelFileIds(),
            delivery(request.delivery()), request.first(), approval, request.clientMessageId(), List.of());
    }

    private static Delivery delivery(String value) {
        if (value == null || value.isBlank()) {
            return Delivery.AUTO;
        }
        return switch (value.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "queue" -> Delivery.QUEUE;
            case "steer" -> Delivery.STEER;
            default -> throw new ServiceException(400, "INVALID_ARGUMENT", "delivery 只能是 queue 或 steer");
        };
    }

    private static List<PermissionRule> permissionRules(JsonNode body) {
        JsonNode node = body == null ? null : body.get("permission_rules");
        if (node == null || node.isNull()) {
            return null;
        }
        if (!node.isArray()) {
            throw new IllegalArgumentException("permission_rules 必须是数组或 null");
        }
        List<PermissionRule> rules = new ArrayList<>();
        node.forEach(item -> {
            if (!item.isObject()) {
                throw new IllegalArgumentException("权限规则必须是对象");
            }
            rules.add(PermissionRule.of(textValue(item, "tool"),
                textValue(item, "resource"), textValue(item, "effect")));
        });
        return rules;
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

    private static String textValue(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value == null || value.isNull() ? null : value.asString();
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
