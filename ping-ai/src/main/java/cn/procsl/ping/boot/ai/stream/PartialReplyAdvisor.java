package cn.procsl.ping.boot.ai.stream;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.MessagePart;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.messages.part.TextPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** 流被取消或异常中断时保存已生成的部分回复。 */
@Slf4j
public final class PartialReplyAdvisor implements StreamAdvisor {

    private static final int ORDER = SessionMemoryAdvisor.DEFAULT_ORDER - 100;

    private final SessionService sessions;
    private final String sessionId;

    public PartialReplyAdvisor(SessionService sessions, String sessionId) {
        this.sessions = Objects.requireNonNull(sessions, "sessionService 不能为空");
        this.sessionId = Objects.requireNonNull(sessionId, "sessionId 不能为空");
    }

    @Override
    public String getName() {
        return "PartialReplyAdvisor";
    }

    @Override
    public int getOrder() {
        return ORDER;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request,
                                                 StreamAdvisorChain chain) {
        StringBuilder text = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        AtomicBoolean persisted = new AtomicBoolean();
        return chain.nextStream(request)
            .doOnNext(response -> collect(response.chatResponse(), text, reasoning))
            .doOnCancel(() -> persist(text, reasoning, persisted))
            .doOnError(error -> persist(text, reasoning, persisted));
    }

    private static void collect(ChatResponse response, StringBuilder text,
                                StringBuilder reasoning) {
        if (response == null) {
            return;
        }
        Generation result = response.getResult();
        if (result == null) {
            return;
        }
        AssistantMessage output = result.getOutput();
        for (MessagePart part : output.getParts()) {
            appendPart(part, text, reasoning);
        }
    }

    private static void appendPart(MessagePart part, StringBuilder text,
                                   StringBuilder reasoning) {
        if (part instanceof TextPart delta) {
            appendIfPresent(text, delta.text());
            return;
        }
        if (part instanceof ReasoningPart delta) {
            appendIfPresent(reasoning, delta.text());
        }
    }

    private static void appendIfPresent(StringBuilder target, String value) {
        if (value != null) {
            target.append(value);
        }
    }

    private void persist(StringBuilder text, StringBuilder reasoning, AtomicBoolean persisted) {
        if (text.isEmpty() && reasoning.isEmpty()) {
            return;
        }
        if (!persisted.compareAndSet(false, true)) {
            return;
        }
        try {
            sessions.appendMessage(sessionId, interruptedMessage(text, reasoning));
        } catch (RuntimeException error) {
            log.warn("保存部分回复失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }

    private static AssistantMessage interruptedMessage(StringBuilder text,
                                                       StringBuilder reasoning) {
        List<MessagePart> parts = new ArrayList<>();
        if (!text.isEmpty()) {
            parts.add(TextPart.of(text.toString()));
        }
        if (!reasoning.isEmpty()) {
            parts.add(ReasoningPart.of(reasoning.toString()));
        }
        return AssistantMessage.builder()
            .parts(parts)
            .properties(Map.of(SessionMetadata.INTERRUPTED, true))
            .build();
    }
}
