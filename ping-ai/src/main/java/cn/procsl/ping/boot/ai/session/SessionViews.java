package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.session.SessionManager.FileAttachmentView;
import cn.procsl.ping.boot.ai.session.SessionManager.MessagePartView;
import cn.procsl.ping.boot.ai.session.SessionManager.MessageScope;
import cn.procsl.ping.boot.ai.session.SessionManager.MessageView;
import cn.procsl.ping.boot.ai.session.SessionManager.SessionPage;
import cn.procsl.ping.boot.ai.session.SessionManager.SessionView;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolCallView;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolResultView;
import cn.procsl.ping.boot.ai.session.SessionManager.UsageView;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.workspace.Workspace;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.messages.part.ToolCallPart;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

class SessionViews {

    private static final EventType ERROR_EVENT_TYPE = EventType.of("PING.AI.ERROR");
    private static final EventType USAGE_EVENT_TYPE = EventType.of("PING.AI.USAGE");

    private final SessionStore store;
    private final SessionSettings settings;
    private final SessionInbox inbox;
    private final TurnRunner runner;
    private final MediaFileService mediaFiles;
    private final Workspaces workspaces;

    SessionViews(SessionStore store, SessionSettings settings, SessionInbox inbox,
                 TurnRunner runner, MediaFileService mediaFiles, Workspaces workspaces) {
        this.store = Objects.requireNonNull(store, "store 不能为空");
        this.settings = Objects.requireNonNull(settings, "settings 不能为空");
        this.inbox = Objects.requireNonNull(inbox, "inbox 不能为空");
        this.runner = Objects.requireNonNull(runner, "runner 不能为空");
        this.mediaFiles = Objects.requireNonNull(mediaFiles, "mediaFiles 不能为空");
        this.workspaces = Objects.requireNonNull(workspaces, "workspaces 不能为空");
    }

    SessionPage list(int offset, int limit) {
        int pageNumber = Math.max(offset, 1) - 1;
        int size = Math.min(Math.max(limit, 1), 100);
        List<Session> all = store.allSorted();
        long pageOffset = (long) pageNumber * size;
        List<Session> page = pageOffset >= all.size() ? List.of()
            : all.subList((int) pageOffset, (int) Math.min((long) all.size(), pageOffset + size));
        return new SessionPage(all.size(), page.stream()
            .map(session -> toView(session, false, false)).toList());
    }

    SessionView find(String sessionId, boolean runtimeOnly) {
        Session session = store.require(sessionId);
        return toView(session, !runtimeOnly, true);
    }

    SessionView toView(Session session) {
        return toView(session, true, true);
    }

    private SessionView toView(Session session, boolean includeConfig, boolean includePending) {
        SessionSettings.Config config = includeConfig ? settings.viewConfig(session.id()) : null;
        SessionManager.SessionState state = runner.stateOf(session.id());
        Workspace workspace = workspaces.open(settings.workspaceId(session.id()));
        return new SessionView(
            session.id(),
            SessionStore.titleOf(session),
            config == null ? null : config.agentId(),
            config == null ? null : config.modelId(),
            config == null ? null : config.modelName(),
            config == null ? null : config.reasoningEffort(),
            config == null ? Map.of() : config.toolConfirmations(),
            SessionStore.isArchived(session),
            session.createdAt(), session.expiresAt(),
            state.status(), state.stopReason(),
            includePending ? state.pendingApproval() : null,
            workspace.id(), workspace.name());
    }

    List<MessageView> messages(String sessionId, MessageScope scope) {
        store.require(sessionId);
        MessageScope mode = scope == null ? MessageScope.ALL : scope;
        List<MessageView> result = new ArrayList<>();
        if (mode != MessageScope.PENDING) {
            for (SessionEvent event : store.timelineEvents(sessionId)) {
                result.add(eventView(event));
            }
        }
        if (mode != MessageScope.HISTORY) {
            for (SessionInbox.Item item : inbox.list(sessionId)) {
                result.add(pendingMessage(item));
            }
        }
        return result;
    }

    private MessageView pendingMessage(SessionInbox.Item item) {
        String text = item.text() == null ? "" : item.text();
        List<MessagePartView> parts = text.isEmpty()
            ? List.of() : List.of(new MessagePartView("text", text, null, null, null));
        return new MessageView(item.id(), "user", text, null,
            List.of(), false, List.of(), parts, parseInstant(item.createdAt()),
            null, describeAttachments(item.fileIds()), item.status(), item.delivery());
    }

    private MessageView eventView(SessionEvent event) {
        if (USAGE_EVENT_TYPE.equals(event.getType())) {
            Map<String, Object> payload = event.getPayload();
            return new MessageView(event.getId(), "usage", "", null,
                List.of(), false, List.of(), List.of(), event.getTimestamp(),
                new UsageView(tokenValue(payload.get("prompt_tokens")),
                    tokenValue(payload.get("completion_tokens")),
                    tokenValue(payload.get("total_tokens"))), List.of(), "complete", null);
        }
        if (ERROR_EVENT_TYPE.equals(event.getType())) {
            Map<String, Object> payload = event.getPayload();
            String code = payload.get("code") == null ? null : payload.get("code").toString();
            String message = payload.get("message") == null ? null : payload.get("message").toString();
            if (message == null || message.isBlank()) {
                message = code == null || code.isBlank() ? "模型执行失败" : code;
            }
            return new MessageView(event.getId(), "error", message, null,
                List.of(), false, List.of(), List.of(), event.getTimestamp(), null, List.of(), "error", null);
        }
        return messageView(event.getId(), event.getMessage(), event.getTimestamp());
    }

    private MessageView messageView(String id, Message message, Instant timestamp) {
        return new MessageView(
            id,
            message.getMessageType().getValue(),
            message.getText(),
            reasoning(message),
            toolCalls(message),
            interrupted(message),
            toolResults(message),
            parts(message),
            timestamp,
            null,
            describeAttachments(MediaFileService.fileIdsOf(message.getMetadata())),
            interrupted(message) ? "interrupted" : "complete",
            null);
    }

    private List<FileAttachmentView> describeAttachments(List<String> fileIds) {
        List<MediaFileService.FileInfo> infos = mediaFiles.describe(fileIds);
        if (infos == null) {
            return List.of();
        }
        return infos.stream()
            .map(info -> new FileAttachmentView(info.id(), info.name(), info.contentType(), info.size()))
            .toList();
    }

    private static Integer tokenValue(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value == null) {
            return null;
        }
        try {
            return Integer.valueOf(value.toString());
        } catch (NumberFormatException error) {
            return null;
        }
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
        return Boolean.TRUE.equals(message.getMetadata().get(SessionMetadata.INTERRUPTED));
    }

    private static String reasoning(Message message) {
        if (!(message instanceof AssistantMessage assistant) || assistant.getReasoning() == null) {
            return null;
        }
        return assistant.getReasoning().stream()
            .map(ReasoningPart::text).filter(Objects::nonNull).collect(Collectors.joining());
    }

    private static List<ToolCallView> toolCalls(Message message) {
        if (!(message instanceof AssistantMessage assistant)) {
            return List.of();
        }
        return assistant.getToolCalls().stream()
            .map(call -> new ToolCallView(call.id(), call.name(), call.arguments())).toList();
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
                parts.add(new MessagePartView("tool_call", null, call.id(), call.name(), call.arguments()));
            }
        }
        return parts;
    }

    private static List<ToolResultView> toolResults(Message message) {
        if (!(message instanceof ToolResponseMessage response)) {
            return List.of();
        }
        return response.getResults().stream().map(SessionViews::toolResult).toList();
    }

    private static ToolResultView toolResult(ToolResultPart part) {
        EventMapper.ToolResultPayload mapped = EventMapper.toToolResult(part);
        return new ToolResultView(mapped.id(), mapped.name(), mapped.result(), mapped.isError());
    }
}
