package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.tool.ToolResultMapper;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import cn.procsl.ping.boot.ai.turn.SessionState;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.session.Session;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

@Service
public class SessionQueryService {

    private final SessionLifecycleService sessionService;
    private final SessionConfigService configService;
    private final SessionHistoryService historyService;
    private final InboxService inboxService;
    private final ConversationService conversationService;
    private final MediaFileService files;

    public SessionQueryService(SessionLifecycleService sessionService,
                               SessionConfigService configService,
                               SessionHistoryService historyService,
                               InboxService inboxService,
                               ConversationService conversationService,
                               MediaFileService files) {
        this.sessionService = sessionService;
        this.configService = configService;
        this.historyService = historyService;
        this.inboxService = inboxService;
        this.conversationService = conversationService;
        this.files = files;
    }

    @Transactional(readOnly = true)
    public SessionPage findSessions(int offset, int limit) {
        int pageNumber = Math.max(offset, 1) - 1;
        int size = Math.min(Math.max(limit, 1), 100);
        int pageOffset = (int) Math.min((long) pageNumber * size, Integer.MAX_VALUE);
        Page result = sessionService.findAgentSessions(pageOffset, size);
        return new SessionPage(result.total(), result.items().stream()
            .map(item -> view(item, true, false)).toList());
    }

    @Transactional(readOnly = true)
    public SessionView findSession(String sessionId, boolean runtimeOnly) {
        Session session = sessionService.findSession(sessionId);
        if (runtimeOnly) {
            SessionState state = conversationService.stateOf(session.id());
            return new SessionView(session.id(), title(session), null, null, null, null,
                Map.of(), isArchived(session),
                session.createdAt(), session.expiresAt(),
                state.status(), state.stopReason(), state.pendingApproval());
        }
        return toView(session);
    }

    @Transactional(readOnly = true)
    public List<MessageView> findMessages(String sessionId, String view) {
        String mode = view == null ? "all" : view;
        List<MessageView> result = new ArrayList<>();
        if (!"pending".equals(mode)) {
            for (HistoryItem item : historyService.findHistory(sessionId)) {
                result.add(viewHistory(item));
            }
        }
        if (!"history".equals(mode)) {
            for (InboxItem item : inboxService.inbox(sessionId)) {
                result.add(pendingMessage(item));
            }
        }
        return result;
    }

    public SessionView toView(Session session) {
        return view(session, true, true);
    }

    private SessionView view(Session session, boolean includeConfig, boolean includePending) {
        SessionConfig config = configService.sessionConfig(session);
        SessionState state = conversationService.stateOf(session.id());
        return new SessionView(
            session.id(),
            title(session),
            includeConfig ? config.agentId() : null,
            includeConfig ? config.modelId() : null,
            includeConfig ? config.modelName() : null,
            includeConfig ? config.reasoningEffort() : null,
            config.toolConfirmations(),
            isArchived(session),
            session.createdAt(),
            session.expiresAt(),
            state.status(),
            state.stopReason(),
            includePending ? state.pendingApproval() : null);
    }

    private MessageView pendingMessage(InboxItem item) {
        String text = item.text() == null ? "" : item.text();
        List<MessagePartView> parts = text.isEmpty()
            ? List.of() : List.of(new MessagePartView("text", text, null, null, null));
        return new MessageView(item.id(), "user", text, null,
            List.of(), false, List.of(), parts, parseInstant(item.createdAt()),
            null, describeAttachments(item.fileIds()), item.status(), item.delivery());
    }

    private MessageView viewHistory(HistoryItem item) {
        if (item.isError()) {
            String message = item.errorMessage();
            if (message == null || message.isBlank()) {
                message = item.errorCode() == null || item.errorCode().isBlank()
                    ? "模型执行失败" : item.errorCode();
            }
            return new MessageView(item.id(), "error", message, null,
                List.of(), false, List.of(), List.of(), item.timestamp(), null, List.of(), "error", null);
        }
        if (item.isUsage()) {
            Usage usage = item.usage();
            return new MessageView(item.id(), "usage", "", null,
                List.of(), false, List.of(), List.of(), item.timestamp(),
                new UsageView(usage.promptTokens(), usage.completionTokens(),
                    usage.totalTokens()), List.of(), "complete", null);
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
            attachments(message),
            interrupted(message) ? "interrupted" : "complete",
            null);
    }

    private List<FileAttachmentView> attachments(Message message) {
        return describeAttachments(MediaFileService.fileIdsOf(message.getMetadata()));
    }

    private List<FileAttachmentView> describeAttachments(List<String> fileIds) {
        if (files == null) {
            return List.of();
        }
        return files.describe(fileIds).stream()
            .map(info -> new FileAttachmentView(info.id(), info.name(), info.contentType(), info.size()))
            .toList();
    }

    private static Instant parseInstant(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value);
        } catch (RuntimeException error) {
            return null;
        }
    }

    private static boolean interrupted(Message message) {
        Object value = message.getMetadata().get(SessionMetadata.INTERRUPTED);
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
            .map(SessionQueryService::toolResult)
            .toList();
    }

    private static ToolResultView toolResult(ToolResultPart part) {
        ToolResultMapper.Payload mapped = ToolResultMapper.toPayload(part);
        return new ToolResultView(mapped.id(), mapped.name(),
            mapped.result(), mapped.isError());
    }

    private static boolean isArchived(Session session) {
        return session.metadata() != null
            && Boolean.TRUE.equals(session.metadata().get(SessionMetadata.ARCHIVED));
    }

    private static String title(Session session) {
        if (session.metadata() == null) {
            return SessionMetadata.DEFAULT_TITLE;
        }
        Object title = session.metadata().get(SessionMetadata.TITLE);
        return title == null ? SessionMetadata.DEFAULT_TITLE : title.toString();
    }
}
