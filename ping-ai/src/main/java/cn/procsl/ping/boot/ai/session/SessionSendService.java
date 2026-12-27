package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import cn.procsl.ping.boot.ai.turn.SessionState;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SessionSendService {

    public static final String MESSAGE_QUEUED = "message.queued";
    private static final int MAX_TRACKED_CLIENT_MESSAGES = 500;

    private final ConversationService conversations;
    private final InboxService inbox;
    private final Map<String, Set<String>> clientMessageIds = new ConcurrentHashMap<>();

    public SessionSendService(ConversationService conversations, InboxService inbox) {
        this.conversations = conversations;
        this.inbox = inbox;
    }

    public Flux<StreamEvent> sendMessage(String sessionId, SendMessageCommand cmd) {
        SendMessageCommand command = cmd == null
            ? new SendMessageCommand(null, null, null, null, null, null, null) : cmd;
        if (command.approval() != null) {
            if ((command.text() != null && !command.text().isBlank())
                    || !command.fileIds().isEmpty() || !command.modelFileIds().isEmpty()) {
                throw invalidArgument("approval 不能与文本或附件同时发送");
            }
            SendMessageCommand.Approval approval = command.approval();
            if (approval.questionId() == null || approval.questionId().isBlank()) {
                throw invalidArgument("question_id 不能为空");
            }
            if (approval.decisions() == null) {
                throw invalidArgument("decisions 不能为空");
            }
            return conversations.decide(sessionId, approval.questionId(), approval.decisions());
        }
        if (command.clientMessageId() != null && !command.clientMessageId().isBlank()
                && !registerClientMessage(sessionId, command.clientMessageId())) {
            return Flux.empty();
        }
        String deliveryOverride = command.delivery();
        if (deliveryOverride != null && !deliveryOverride.isBlank()) {
            return enqueue(sessionId, command, deliveryOverride);
        }
        if (shouldQueue(sessionId)) {
            return enqueue(sessionId, command, null);
        }
        try {
            return conversations.chat(sessionId, command.text(), command.fileIds(), command.modelFileIds());
        } catch (ServiceException error) {
            if ("AGENT_BUSY".equals(error.getCode())) {
                return enqueue(sessionId, command, null);
            }
            throw error;
        }
    }

    public void clearSession(String sessionId) {
        clientMessageIds.remove(sessionId);
    }

    private boolean registerClientMessage(String sessionId, String clientMessageId) {
        Set<String> seen = clientMessageIds.computeIfAbsent(sessionId, k -> ConcurrentHashMap.newKeySet());
        synchronized (seen) {
            if (seen.contains(clientMessageId)) {
                return false;
            }
            if (seen.size() >= MAX_TRACKED_CLIENT_MESSAGES) {
                String oldest = seen.iterator().next();
                seen.remove(oldest);
            }
            seen.add(clientMessageId);
            return true;
        }
    }

    private Flux<StreamEvent> enqueue(String sessionId, SendMessageCommand cmd, String delivery) {
        String requestedDelivery = delivery != null ? delivery : cmd.delivery();
        String effectiveDelivery = InboxItem.DELIVERY_STEER.equalsIgnoreCase(requestedDelivery)
            ? InboxItem.DELIVERY_STEER : InboxItem.DELIVERY_QUEUE;
        inbox.addInbox(sessionId, cmd.text(), cmd.fileIds(), cmd.modelFileIds(),
            effectiveDelivery, Boolean.TRUE.equals(cmd.first()));
        return Flux.just(StreamEvent.of(MESSAGE_QUEUED, Map.of(
            "session_id", sessionId, "status", "queued")));
    }

    private boolean shouldQueue(String sessionId) {
        SessionState state = conversations.state(sessionId);
        return "RUNNING".equals(state.status())
            || "PARKED".equals(state.status())
            || state.pendingApproval() != null;
    }

    private static ServiceException invalidArgument(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }
}
