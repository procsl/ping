package cn.procsl.ping.boot.ai.session.internal.turn;

import cn.procsl.ping.boot.ai.media.MediaFileService;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.AdvisorChain;
import org.springframework.ai.chat.client.advisor.api.BaseAdvisor;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.advisor.SessionContexts;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import java.util.function.Function;

public final class SteerAdvisor implements BaseAdvisor {

    private final TurnService turns;
    private final Function<String, List<Steer>> pending;
    private final BiConsumer<String, List<String>> consumed;
    private final AtomicInteger invocations = new AtomicInteger();

    public SteerAdvisor(TurnService turns, Function<String, List<Steer>> pending,
                        BiConsumer<String, List<String>> consumed) {
        this.turns = turns;
        this.pending = pending;
        this.consumed = consumed;
    }

    @Override
    public int getOrder() {
        return SessionMemoryAdvisor.DEFAULT_ORDER + 50;
    }

    @Override
    public ChatClientRequest before(ChatClientRequest request, AdvisorChain chain) {
        if (invocations.getAndIncrement() == 0) {
            return request;
        }
        String sessionId = SessionContexts.sessionId(request.context());
        List<Steer> items = pending.apply(sessionId);
        if (items == null || items.isEmpty()) {
            return request;
        }
        TurnStatus status = turns.status(sessionId);
        if (status == null || !status.isRunning()) {
            return request;
        }

        List<UserMessage> messages = new ArrayList<>();
        List<SessionEvent> events = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        for (Steer item : items) {
            UserMessage message = toUserMessage(item);
            messages.add(message);
            events.add(SessionEvent.builder().id(UUID.randomUUID().toString())
                .sessionId(sessionId).message(message).build());
            ids.add(item.itemId());
        }
        try {
            turns.append(sessionId, status, events);
        } catch (IllegalStateException error) {
            return request;
        }
        consumed.accept(sessionId, ids);

        List<Message> merged = new ArrayList<>(request.prompt().getInstructions());
        merged.addAll(messages);
        return request.mutate()
            .prompt(request.prompt().mutate().messages(merged).build())
            .build();
    }

    @Override
    public ChatClientResponse after(ChatClientResponse response, AdvisorChain chain) {
        return response;
    }

    private static UserMessage toUserMessage(Steer item) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        if (!item.fileIds().isEmpty()) {
            metadata.put(MediaFileService.FILE_IDS_METADATA, item.fileIds());
        }
        return UserMessage.builder().text(item.text() == null ? "" : item.text()).metadata(metadata).build();
    }

    public record Steer(String itemId, String text, List<String> fileIds) {
        public Steer {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
        }
    }
}
