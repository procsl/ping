package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.core.InboxItem;
import cn.procsl.ping.boot.ai.core.MediaFileService;
import cn.procsl.ping.boot.ai.core.ServiceException;
import cn.procsl.ping.boot.ai.core.SessionManager;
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
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/** 会话管理接口。 */
@RestController
@RequestMapping("/v1/ai/sessions")
@RequiredArgsConstructor
public class SessionController {

    private final SessionManager sessions;
    private final MediaFileService files;

    @GetMapping
    public SessionPage list(@RequestParam(defaultValue = "1") int offset,
                            @RequestParam(defaultValue = "20") int limit) {
        int page = Math.max(offset, 1) - 1;
        int size = Math.min(Math.max(limit, 1), 100);

        SessionManager.Page result =
            sessions.findAgentSessions(page * size, size);
        List<SessionView> all = result.items().stream()
            .map(this::view)
            .toList();
        return new SessionPage(result.total(), all);
    }

    @PostMapping
    public ResponseEntity<SessionView> create(
        @RequestBody(required = false) CreateSession body) {
        String title = body == null || body.title() == null || body.title().isBlank()
            ? "新会话" : body.title().trim();
        Long agentId = body == null ? null : body.agentId();
        Map<String, Boolean> toolConfirmations = body == null ? null : body.toolConfirmations();
        Session session = sessions.createSession(title, agentId, toolConfirmations);
        return ResponseEntity.status(HttpStatus.CREATED).body(view(session));
    }

    @GetMapping("/{sessionId}")
    public SessionView get(@PathVariable String sessionId) {
        return view(sessions.findSession(sessionId));
    }

    @DeleteMapping("/{sessionId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@PathVariable String sessionId) {
        sessions.deleteSession(sessionId);
    }

    @PostMapping("/{sessionId}/branch")
    public ResponseEntity<SessionView> branch(@PathVariable String sessionId,
                                              @RequestBody MessageOperation body) {
        Session branch = sessions.branch(sessionId, requireUserMessageIndex(body));
        return ResponseEntity.status(HttpStatus.CREATED).body(view(branch));
    }

    @PostMapping("/{sessionId}/rewind")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void rewind(@PathVariable String sessionId,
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
    public SessionManager.SessionState state(@PathVariable String sessionId) {
        return sessions.state(sessionId);
    }

    @GetMapping("/{sessionId}/config")
    public SessionManager.SessionConfig config(@PathVariable String sessionId) {
        return sessions.sessionConfig(sessionId);
    }

    @PutMapping("/{sessionId}/config")
    public SessionManager.SessionConfig updateConfig(@PathVariable String sessionId,
                                                     @RequestBody(required = false) SessionConfigRequest body) {
        return sessions.updateSessionConfig(sessionId,
            body == null ? null : body.agentId(),
            body == null ? null : body.modelId(),
            body == null ? null : body.modelName(),
            body == null ? null : body.toolConfirmations(),
            body == null ? null : body.reasoningEffort());
    }

    @GetMapping("/{sessionId}/inbox")
    public List<InboxItemView> inbox(@PathVariable String sessionId) {
        return inboxViews(sessions.inbox(sessionId));
    }

    @PostMapping("/{sessionId}/inbox")
    public List<InboxItemView> addInbox(@PathVariable String sessionId,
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
    public List<InboxItemView> inboxAction(@PathVariable String sessionId,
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
    public List<MessageView> messages(@PathVariable String sessionId) {
        return sessions.findHistory(sessionId).stream()
            .map(this::viewHistory)
            .toList();
    }

    private MessageView viewHistory(SessionManager.HistoryItem item) {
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
            SessionManager.Usage usage = item.usage();
            return new MessageView(item.id(), "usage", "", null,
                List.of(), false, List.of(), List.of(), item.timestamp(),
                new UsageView(usage.promptTokens(), usage.completionTokens(),
                    usage.totalTokens()), List.of());
        }
        return viewMessage(item);
    }

    private MessageView viewMessage(SessionManager.HistoryItem item) {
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

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Map<String, Object>> handleServiceException(ServiceException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", error.getCode());
        body.put("error_message", error.getMessage());
        return ResponseEntity.status(error.getStatusCode()).body(body);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleIllegalArgument(
        IllegalArgumentException error) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error_code", "INVALID_ARGUMENT");
        body.put("error_message", error.getMessage());
        return ResponseEntity.badRequest().body(body);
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
        ToolResponseMessage.ToolResponse response = part.toToolResponse();
        return new ToolResultView(response.id(), response.name(),
            response.responseData(), part.isError());
    }

    private SessionView view(Session session) {
        return new SessionView(
            session.id(),
            title(session),
            sessions.sessionAgentId(session.id()),
            session.createdAt(),
            session.expiresAt());
    }

    private static String title(Session session) {
        if (session.metadata() == null) {
            return "新会话";
        }
        Object title = session.metadata().get("title");
        return title == null ? "新会话" : title.toString();
    }

    public record CreateSession(String title, Long agentId,
                                Map<String, Boolean> toolConfirmations) {
    }

    public record SessionConfigRequest(Long agentId,
                                       Long modelId, String modelName,
                                       Map<String, Boolean> toolConfirmations,
                                       String reasoningEffort) {
    }

    public record MessageOperation(Integer userMessageIndex) {
    }

    public record SessionView(String id, String title, Long agentId,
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
