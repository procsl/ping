package cn.procsl.ping.boot.ai.session.internal.query;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.session.command.ToolDecision;
import cn.procsl.ping.boot.ai.session.internal.inbox.InboxAdvisor;
import cn.procsl.ping.boot.ai.session.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.session.output.PendingApproval;
import cn.procsl.ping.boot.ai.session.output.SessionState;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.springaicommunity.session.turn.Answer;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnEventTypes;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

final class TimelineProjector {

    private TimelineProjector() {
    }

    static TimelineEvent<?> toView(SessionEvent event, String cursor) {
        EventType type = event.getType();
        if (EventType.MESSAGE.equals(type)) return messageView(event, cursor);
        if (TurnEventTypes.STATUS.equals(type)) {
            TurnStatus status = TurnStatus.from(event);
            String label = status.isParked() ? SessionState.PARKED
                : status.isRunning() ? SessionState.RUNNING : SessionState.IDLE;
            StopReason stop = status.stopReason();
            return new TimelineEvent<>(TimelineEvent.STATUS, event.getId(), cursor, event.getTimestamp(),
                new TimelineEvent.StatusBody(label, status.runId(), stop == null ? null : stop.name()));
        }
        if (TurnEventTypes.QUESTION.equals(type)) {
            try {
                ToolConfirmationQuestion question = ToolConfirmationQuestion.from(event);
                PendingApproval pending = PendingApproval.from(event.getId(), question);
                return new TimelineEvent<>(TimelineEvent.APPROVAL_REQUESTED, event.getId(), cursor,
                    event.getTimestamp(), pending);
            } catch (RuntimeException ignored) {
                return null;
            }
        }
        if (TurnEventTypes.ANSWER.equals(type)) {
            Answer answer = Answer.from(event);
            List<ToolDecision> decisions = new ArrayList<>();
            if (answer.value() instanceof List<?> list) {
                for (Object entry : list) {
                    if (entry instanceof Map<?, ?> map) {
                        decisions.add(new ToolDecision(String.valueOf(map.get("key")),
                            Boolean.TRUE.equals(map.get("allowed")),
                            map.get("message") == null ? null : String.valueOf(map.get("message"))));
                    }
                }
            }
            return new TimelineEvent<>(TimelineEvent.APPROVAL_DECIDED, event.getId(), cursor, event.getTimestamp(),
                new TimelineEvent.DecisionBody(answer.questionEventId(), decisions));
        }
        if (SessionStore.PARTIAL_TYPE.equals(type)) {
            Map<String, Object> payload = event.getPayload();
            Object rawText = payload.get("text");
            Object rawReasoning = payload.get("reasoning");
            String reasoning = rawReasoning == null || rawReasoning.toString().isEmpty()
                ? null : rawReasoning.toString();
            return new TimelineEvent<>(TimelineEvent.ASSISTANT_MESSAGE, event.getId(), cursor, event.getTimestamp(),
                new TimelineEvent.MessageBody(event.getId(), MessageType.ASSISTANT.getValue(),
                    rawText == null ? "" : rawText.toString(), reasoning,
                    List.of(), List.of(), List.of(), true));
        }
        if (SessionStore.ERROR_TYPE.equals(type)) {
            Object code = event.getPayload().get("code");
            Object message = event.getPayload().get("message");
            return new TimelineEvent<>(TimelineEvent.ERROR, event.getId(), cursor, event.getTimestamp(),
                new TimelineEvent.ErrorBody(code == null ? "TURN_ERROR" : code.toString(),
                    message == null ? "" : message.toString()));
        }
        if (SessionStore.USAGE_TYPE.equals(type)) {
            Map<String, Object> payload = event.getPayload();
            return new TimelineEvent<>(TimelineEvent.USAGE, event.getId(), cursor, event.getTimestamp(),
                new TimelineEvent.UsageBody(number(payload.get("prompt_tokens")),
                    number(payload.get("completion_tokens")), number(payload.get("total_tokens"))));
        }
        if (InboxAdvisor.EVENT_TYPE.equals(type)) {
            Map<String, Object> payload = event.getPayload();
            Object reason = payload.get("reason");
            Object itemId = payload.get("itemId");
            return new TimelineEvent<>(TimelineEvent.QUEUE_CHANGED, event.getId(), cursor, event.getTimestamp(),
                new TimelineEvent.QueueBody(queueItems(payload.get("items")),
                    Boolean.TRUE.equals(payload.get("paused")),
                    reason == null ? null : reason.toString(),
                    itemId == null ? null : itemId.toString()));
        }
        if (SessionStore.CONFIG_TYPE.equals(type)) {
            Object clear = event.getPayload().get("clear");
            List<String> cleared = clear instanceof List<?> list
                ? list.stream().map(String::valueOf).toList() : List.of();
            Object values = event.getPayload().get("values");
            @SuppressWarnings("unchecked")
            Map<String, Object> valueMap = values instanceof Map<?, ?> map ? (Map<String, Object>) map : Map.of();
            return new TimelineEvent<>(TimelineEvent.CONFIG_CHANGED, event.getId(), cursor, event.getTimestamp(),
                new TimelineEvent.ConfigBody(valueMap, cleared));
        }
        return null;
    }

    private static TimelineEvent<?> messageView(SessionEvent event, String cursor) {
        Message message = event.getMessage();
        String viewType = switch (message.getMessageType()) {
            case USER -> TimelineEvent.USER_MESSAGE;
            case ASSISTANT -> TimelineEvent.ASSISTANT_MESSAGE;
            default -> TimelineEvent.TOOL_MESSAGE;
        };
        String reasoning = null;
        List<TimelineEvent.ToolCallItem> calls = List.of();
        if (message instanceof AssistantMessage assistant) {
            if (assistant.getReasoning() != null) {
                reasoning = assistant.getReasoning().stream().map(part -> part.text())
                    .filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.joining());
            }
            calls = assistant.getToolCalls().stream()
                .map(call -> new TimelineEvent.ToolCallItem(call.id(), call.name(), call.arguments())).toList();
        }
        List<TimelineEvent.ToolResultItem> results = List.of();
        if (message instanceof ToolResponseMessage toolResponse) {
            results = toolResponse.getResponses().stream().map(response -> {
                String raw = response.responseData() == null ? "" : response.responseData();
                return new TimelineEvent.ToolResultItem(response.id(), response.name(),
                    ToolErrors.strip(raw), ToolErrors.isError(raw));
            }).toList();
        }
        List<String> fileIds = message.getMetadata() == null ? List.of() : MediaFileService.fileIdsOf(message.getMetadata());
        boolean interrupted = Boolean.TRUE.equals(message.getMetadata().get(SessionMetadata.INTERRUPTED));
        return new TimelineEvent<>(viewType, event.getId(), cursor, event.getTimestamp(),
            new TimelineEvent.MessageBody(event.getId(), message.getMessageType().getValue(), message.getText(),
                reasoning, calls, results, fileIds, interrupted));
    }

    private static List<SessionState.QueueItem> queueItems(Object raw) {
        if (!(raw instanceof List<?> list)) return List.of();
        List<SessionState.QueueItem> items = new ArrayList<>();
        for (Object entry : list) {
            if (!(entry instanceof Map<?, ?> map)) continue;
            Object delivery = map.get("delivery");
            List<String> files = map.get("fileIds") instanceof List<?> ids
                ? ids.stream().map(String::valueOf).toList() : List.of();
            items.add(new SessionState.QueueItem(String.valueOf(map.get("itemId")),
                map.get("text") == null ? "" : String.valueOf(map.get("text")),
                delivery == null ? "QUEUE" : delivery.toString(), "QUEUED", files));
        }
        return items;
    }

    private static Integer number(Object value) {
        return value instanceof Number number ? number.intValue() : null;
    }
}
