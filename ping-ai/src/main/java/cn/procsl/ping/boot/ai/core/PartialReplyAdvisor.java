package cn.procsl.ping.boot.ai.core;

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
final class PartialReplyAdvisor implements StreamAdvisor {

    private static final int ORDER = SessionMemoryAdvisor.DEFAULT_ORDER - 100;

    private final SessionService sessions;
    private final String sessionId;

    PartialReplyAdvisor(SessionService sessions, String sessionId) {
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
        if (output == null) {
            return;
        }
        for (MessagePart part : output.getParts()) {
            if (part instanceof TextPart delta && delta.text() != null) {
                text.append(delta.text());
            } else if (part instanceof ReasoningPart delta && delta.text() != null) {
                reasoning.append(delta.text());
            }
        }
    }

    private void persist(StringBuilder text, StringBuilder reasoning, AtomicBoolean persisted) {
        if (text.isEmpty() && reasoning.isEmpty()) {
            return;
        }
        if (!persisted.compareAndSet(false, true)) {
            return;
        }
        List<MessagePart> parts = new ArrayList<>();
        if (!text.isEmpty()) {
            parts.add(TextPart.of(text.toString()));
        }
        if (!reasoning.isEmpty()) {
            parts.add(ReasoningPart.of(reasoning.toString()));
        }
        AssistantMessage message = AssistantMessage.builder()
            .parts(parts)
            .properties(Map.of(SessionManager.INTERRUPTED_METADATA, true))
            .build();
        try {
            sessions.appendMessage(sessionId, message);
        } catch (RuntimeException error) {
            log.warn("保存部分回复失败, sessionId={}: {}", sessionId, error.getMessage());
        }
    }
}
