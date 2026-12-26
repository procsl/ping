package cn.procsl.ping.boot.ai.api;
import cn.procsl.ping.boot.ai.session.SessionUpdate;
import cn.procsl.ping.boot.ai.turn.SessionState;
import cn.procsl.ping.boot.ai.session.SessionConfig;
import cn.procsl.ping.boot.ai.session.HistoryItem;
import cn.procsl.ping.boot.ai.session.Usage;
import cn.procsl.ping.boot.ai.session.Page;

import cn.procsl.ping.boot.ai.session.InboxItem;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.tool.ToolResultMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.session.Session;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/** 会话管理接口。 */
@RestController
@RequestMapping("/v1/ai/sessions")
@RequiredArgsConstructor
public class SessionController {

    private static final TypeReference<Map<String, Boolean>> CONFIRMATIONS_TYPE = new TypeReference<>() {
    };

    private final SessionManager sessions;
    private final MediaFileService files;
    private final JsonMapper json;

    @GetMapping
    public SessionPage listSessions(@RequestParam(defaultValue = "1") int offset,
                            @RequestParam(defaultValue = "20") int limit) {
        int pageNumber = Math.max(offset, 1) - 1;
        int size = Math.min(Math.max(limit, 1), 100);
        int pageOffset = (int) Math.min((long) pageNumber * size, Integer.MAX_VALUE);

        Page result =
            sessions.findAgentSessions(pageOffset, size);
        List<SessionView> all = result.items().stream()
            .map(this::view)
            .toList();
        return new SessionPage(result.total(), all);
    }

    @PostMapping
    public ResponseEntity<SessionView> createSession(
        @RequestBody(required = false) CreateSession body) {
        String title = body == null || body.title() == null || body.title().isBlank()
            ? "新会话" : body.title().trim();
        Long agentId = body == null ? null : body.agentId();
        Map<String, Boolean> toolConfirmations = body == null ? null : body.toolConfirmations();
        Map<String, Object> inherited = new HashMap<>();
        if (body != null && body.modelId() != null) {
            inherited.put(SessionManager.MODEL_ID_METADATA, String.valueOf(body.modelId()));
        }
        if (body != null && body.modelName() != null && !body.modelName().isBlank()) {
            inherited.put(SessionManager.MODEL_NAME_METADATA, body.modelName().trim());
        }
        if (body != null && body.reasoningEffort() != null && !body.reasoningEffort().isBlank()) {
            inherited.put(SessionManager.REASONING_EFFORT_METADATA, body.reasoningEffort().trim());
        }
        Session session = sessions.createSession(title, agentId, toolConfirmations, inherited);
        return ResponseEntity.status(HttpStatus.CREATED).body(view(session));
    }

    @GetMapping("/{sessionId}")
    public SessionView getSession(@PathVariable String sessionId) {
        return view(sessions.findSession(sessionId));
    }

    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void deleteSession(@PathVariable String sessionId) {
        sessions.deleteSession(sessionId);
    }

    @PostMapping("/{sessionId}/branch")
    public ResponseEntity<SessionView> branchSession(@PathVariable String sessionId,
                                              @RequestBody MessageOperation body) {
        Session branch = sessions.branch(sessionId, requireUserMessageIndex(body));
        return ResponseEntity.status(HttpStatus.CREATED).body(view(branch));
    }

    @PostMapping("/{sessionId}/rewind")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void rewindSession(@PathVariable String sessionId,
                       @RequestBody MessageOperation body) {
        sessions.rewind(sessionId, requireUserMessageIndex(body));
    }

    private static int requireUserMessageIndex(MessageOperation body) {
        if (body == null || body.userMessageIndex() == null) {
            throw new IllegalArgumentException("user_message_index 不能为空");
        }
        return body.userMessageIndex();
    }

    @GetMapping("/{sessionId}/state")
    public SessionState getSessionState(@PathVariable String sessionId) {
        return sessions.state(sessionId);
    }

    @PutMapping("/{sessionId}")
    public SessionView updateSession(@PathVariable String sessionId,
                                     @RequestBody(required = false) JsonNode body) {
        if (body != null && !body.isObject()) {
            throw new IllegalArgumentException("请求体必须是 JSON 对象");
        }
        Set<String> provided = new HashSet<>();
        if (body != null) {
            if (body.has("title")) {
                provided.add("title");
            }
            if (body.has("agent_id")) {
                provided.add("agentId");
            }
            if (body.has("model_id")) {
                provided.add("modelId");
            }
            if (body.has("model_name")) {
                provided.add("modelName");
            }
            if (body.has("reasoning_effort")) {
                provided.add("reasoningEffort");
            }
            if (body.has("tool_confirmations")) {
                provided.add("toolConfirmations");
            }
            if (body.has("archived")) {
                provided.add("archived");
            }
        }
        JsonNode archivedNode = body == null ? null : body.get("archived");
        JsonNode confirmationsNode = body == null ? null : body.get("tool_confirmations");
        Map<String, Boolean> confirmations = confirmationsNode == null || confirmationsNode.isNull()
            ? null : json.convertValue(confirmationsNode, CONFIRMATIONS_TYPE);
        return view(sessions.updateSession(sessionId, new SessionUpdate(
            provided,
            textValue(body, "title"),
            longValue(textNode(body, "agent_id")),
            longValue(textNode(body, "model_id")),
            textValue(body, "model_name"),
            textValue(body, "reasoning_effort"),
            confirmations,
            archivedNode == null || archivedNode.isNull() ? null : archivedNode.asBoolean())));
    }

    @PostMapping("/{sessionId}/title/generate")
    public SessionView generateSessionTitle(@PathVariable String sessionId) {
        return view(sessions.generateSessionTitle(sessionId));
    }

    @GetMapping("/{sessionId}/inbox")
    public List<InboxItemView> listSessionInbox(@PathVariable String sessionId) {
        return inboxViews(sessions.inbox(sessionId));
    }

    @PostMapping("/{sessionId}/inbox")
    public List<InboxItemView> addSessionInbox(@PathVariable String sessionId,
                                        @RequestBody InboxAddRequest body) {
        return inboxViews(sessions.addInbox(
            sessionId,
            body == null ? null : body.text(),
            body == null ? null : body.fileIds(),
            body == null ? null : body.modelFileIds(),
            body == null ? null : body.delivery(),
            body != null && Boolean.TRUE.equals(body.first())));
    }

    @PostMapping("/{sessionId}/inbox/action")
    public List<InboxItemView> executeSessionInboxAction(@PathVariable String sessionId,
                                           @RequestBody InboxActionRequest body) {
        return inboxViews(sessions.inboxAction(
            sessionId,
            body == null ? null : body.itemId(),
            body == null ? null : body.action(),
            body == null ? null : body.orderedIds()));
    }

    private List<InboxItemView> inboxViews(List<InboxItem> items) {
        return items.stream()
            .map(item -> new InboxItemView(
                item.id(), item.text(), item.delivery(),
                files.describe(item.fileIds()).stream()
                    .map(info -> new FileAttachmentView(
                        info.id(), info.name(), info.contentType(), info.size()))
                    .toList(),
                item.fileIds(), item.modelFileIds(), item.createdAt()))
            .toList();
    }

    public record InboxAddRequest(String text, List<String> fileIds, List<String> modelFileIds,
                                  String delivery, Boolean first) {
    }

    public record InboxActionRequest(String itemId, String action, List<String> orderedIds) {
    }

    public record InboxItemView(String id, String text, String delivery,
                                List<FileAttachmentView> attachments,
                                List<String> fileIds, List<String> modelFileIds,
                                String createdAt) {
    }

    @GetMapping("/{sessionId}/messages")
    public List<MessageView> listSessionMessages(@PathVariable String sessionId) {
        return sessions.findHistory(sessionId).stream()
            .map(this::viewHistory)
            .toList();
    }

    private MessageView viewHistory(HistoryItem item) {
        if (item.isError()) {
            String message = item.errorMessage();
            if (message == null || message.isBlank()) {
                message = item.errorCode() == null || item.errorCode().isBlank()
                    ? "模型执行失败" : item.errorCode();
            }
            return new MessageView(item.id(), "error", message, null,
                List.of(), false, List.of(), List.of(), item.timestamp(), null, List.of());
        }
        if (item.isUsage()) {
            Usage usage = item.usage();
            return new MessageView(item.id(), "usage", "", null,
                List.of(), false, List.of(), List.of(), item.timestamp(),
                new UsageView(usage.promptTokens(), usage.completionTokens(),
                    usage.totalTokens()), List.of());
        }
        return viewMessage(item);
    }

    private MessageView viewMessage(HistoryItem item) {
        Message message = item.message();
        return new MessageView(
            item.id(),
            message.getMessageType().getValue(),
            message.getText(),
            reasoning(message),
            toolCalls(message),
            interrupted(message),
            toolResults(message),
            parts(message),
            item.timestamp(),
            null,
            attachments(message));
    }

    private List<FileAttachmentView> attachments(Message message) {
        List<String> fileIds = MediaFileService.fileIdsOf(message.getMetadata());
        return files.describe(fileIds).stream()
            .map(info -> new FileAttachmentView(info.id(), info.name(), info.contentType(), info.size()))
            .toList();
    }

    private static boolean interrupted(Message message) {
        Object value = message.getMetadata().get(SessionManager.INTERRUPTED_METADATA);
        return Boolean.TRUE.equals(value);
    }

    private static String reasoning(Message message) {
        if (!(message instanceof AssistantMessage assistant)
            || assistant.getReasoning() == null) {
            return null;
        }
        return assistant.getReasoning().stream()
            .map(ReasoningPart::text)
            .filter(Objects::nonNull)
            .collect(Collectors.joining());
    }

    private static List<ToolCallView> toolCalls(Message message) {
        if (!(message instanceof AssistantMessage assistant)) {
            return List.of();
        }
        return assistant.getToolCalls().stream()
            .map(call -> new ToolCallView(call.id(), call.name(), call.arguments()))
            .toList();
    }

    private static List<MessagePartView> parts(Message message) {
        if (!(message instanceof AssistantMessage assistant)) {
            return List.of();
        }
        List<MessagePartView> parts = new ArrayList<>();
        for (MessagePart part : assistant.getParts()) {
            if (part instanceof TextPart text && text.text() != null && !text.text().isEmpty()) {
                parts.add(new MessagePartView("text", text.text(), null, null, null));
            } else if (part instanceof ReasoningPart reasoning && reasoning.text() != null) {
                parts.add(new MessagePartView("reasoning", reasoning.text(), null, null, null));
            } else if (part instanceof ToolCallPart tool) {
                AssistantMessage.ToolCall call = tool.toolCall();
                parts.add(new MessagePartView("tool_call", null, call.id(), call.name(),
                    call.arguments()));
            }
        }
        return parts;
    }

    private static List<ToolResultView> toolResults(Message message) {
        if (!(message instanceof ToolResponseMessage response)) {
            return List.of();
        }
        return response.getResults().stream()
            .map(SessionController::toolResult)
            .toList();
    }

    private static ToolResultView toolResult(ToolResultPart part) {
        ToolResultMapper.Payload mapped = ToolResultMapper.toPayload(part);
        return new ToolResultView(mapped.id(), mapped.name(),
            mapped.result(), mapped.isError());
    }

    private SessionView view(Session session) {
        SessionConfig config = sessions.sessionConfig(session);
        return new SessionView(
            session.id(),
            title(session),
            config.agentId(),
            config.modelId(),
            config.modelName(),
            config.reasoningEffort(),
            config.toolConfirmations(),
            session.metadata() != null
                && Boolean.TRUE.equals(session.metadata().get(SessionManager.ARCHIVED_METADATA)),
            session.createdAt(),
            session.expiresAt());
    }

    private static String textValue(JsonNode body, String field) {
        JsonNode node = textNode(body, field);
        return node == null ? null : node.asString();
    }

    private static JsonNode textNode(JsonNode body, String field) {
        if (body == null || !body.has(field)) {
            return null;
        }
        JsonNode node = body.get(field);
        return node == null || node.isNull() ? null : node;
    }

    private static Long longValue(JsonNode node) {
        if (node == null) {
            return null;
        }
        if (node.isNumber()) {
            return node.asLong();
        }
        String value = node.asString().trim();
        return value.isEmpty() ? null : Long.valueOf(value);
    }

    private static String title(Session session) {
        if (session.metadata() == null) {
            return SessionManager.DEFAULT_TITLE;
        }
        Object title = session.metadata().get(SessionManager.TITLE_METADATA);
        return title == null ? SessionManager.DEFAULT_TITLE : title.toString();
    }

    public record CreateSession(String title, Long agentId,
                                Map<String, Boolean> toolConfirmations,
                                Long modelId, String modelName, String reasoningEffort) {
    }



    public record MessageOperation(Integer userMessageIndex) {
    }

    public record SessionView(String id, String title, Long agentId, Long modelId,
                              String modelName, String reasoningEffort,
                              Map<String, Boolean> toolConfirmations, boolean archived,
                              Instant createdAt, Instant expiresAt) {
    }

    public record SessionPage(long total, List<SessionView> items) {
    }

    public record MessageView(String id, String type, String text, String reasoning,
                              List<ToolCallView> toolCalls, boolean interrupted,
                              List<ToolResultView> toolResults,
                              List<MessagePartView> parts, Instant createdAt,
                              UsageView usage, List<FileAttachmentView> attachments) {
    }

    public record FileAttachmentView(String id, String name, String contentType, long size) {
    }

    public record MessagePartView(String type, String text, String id,
                                  String name, String arguments) {
    }

    public record UsageView(Integer promptTokens, Integer completionTokens,
                            Integer totalTokens) {
    }

    public record ToolCallView(String id, String name, String arguments) {
    }

    public record ToolResultView(String id, String name, String result, boolean isError) {
    }
}
