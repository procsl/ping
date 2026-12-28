package cn.procsl.ping.boot.ai.session.internal.runtime;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.session.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public final class TurnStreamAdvisor implements StreamAdvisor {

    private final String sessionId;
    private final String turnId;
    private final SessionStore store;
    private final TurnService turns;
    private final SessionStreams streams;
    private final Runnable onPersisted;
    private final Object partialLock = new Object();
    private final StringBuilder partialText = new StringBuilder();
    private final StringBuilder partialReasoning = new StringBuilder();
    private final AtomicReference<String> lastUsageKey = new AtomicReference<>();
    private final AtomicReference<Boolean> errorPersisted = new AtomicReference<>(false);

    public TurnStreamAdvisor(String sessionId, String turnId, SessionStore store, TurnService turns,
                             SessionStreams streams, Runnable onPersisted) {
        this.sessionId = sessionId;
        this.turnId = turnId;
        this.store = store;
        this.turns = turns;
        this.streams = streams;
        this.onPersisted = onPersisted == null ? () -> { } : onPersisted;
    }

    @Override
    public String getName() {
        return "TurnStreamAdvisor";
    }

    @Override
    public int getOrder() {
        return TurnStatusAdvisor.DEFAULT_ORDER - 50;
    }

    @Override
    public Flux<ChatClientResponse> adviseStream(ChatClientRequest request, StreamAdvisorChain chain) {
        return chain.nextStream(request)
            .doOnNext(this::consume)
            .doOnComplete(this::onComplete)
            .doOnCancel(this::onCancel)
            .onErrorResume(error -> {
                onError(error);
                return Flux.error(error);
            });
    }

    private void consume(ChatClientResponse response) {
        ChatResponse chat = response.chatResponse();
        Generation generation = chat == null ? null : chat.getResult();
        if (generation == null || generation.getOutput() == null) return;
        AssistantMessage output = generation.getOutput();
        if (!output.getToolCalls().isEmpty()) clearPartial();
        if (StringUtils.hasText(output.getText())) {
            String text = output.getText();
            synchronized (partialLock) {
                partialText.append(text);
            }
            streams.publishDelta(sessionId, new TimelineEvent<>(TimelineEvent.TEXT_DELTA, turnId, null,
                Instant.now(), new TimelineEvent.DeltaBody(text)));
        }
        if (output.getReasoning() != null) {
            String reasoning = output.getReasoning().stream().map(part -> part.text())
                .filter(Objects::nonNull).reduce("", (left, right) -> left + right);
            if (StringUtils.hasText(reasoning)) {
                synchronized (partialLock) {
                    partialReasoning.append(reasoning);
                }
                streams.publishDelta(sessionId, new TimelineEvent<>(TimelineEvent.REASONING_DELTA, turnId, null,
                    Instant.now(), new TimelineEvent.DeltaBody(reasoning)));
            }
        }
        var responseMetadata = chat.getMetadata();
        if (responseMetadata != null && responseMetadata.getUsage() != null) {
            var usage = responseMetadata.getUsage();
            if (usage.getTotalTokens() != null && usage.getTotalTokens() > 0) {
                String key = usage.getPromptTokens() + ":" + usage.getCompletionTokens() + ":" + usage.getTotalTokens();
                if (!key.equals(lastUsageKey.getAndSet(key))) {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("prompt_tokens", usage.getPromptTokens());
                    payload.put("completion_tokens", usage.getCompletionTokens());
                    payload.put("total_tokens", usage.getTotalTokens());
                    store.appendUsage(sessionId, payload);
                    onPersisted.run();
                }
            }
        }
    }

    private void onComplete() {
        TurnStatus status = turns.status(sessionId);
        StopReason reason = status == null ? null : status.stopReason();
        if (reason == StopReason.STOPPED || reason == StopReason.CANCELLED || reason == StopReason.ERROR) {
            appendPartial();
        }
        if (reason == StopReason.ERROR) persistError("TURN_ERROR", "回合异常结束");
        onPersisted.run();
    }

    private void onCancel() {
        appendPartial();
        onPersisted.run();
    }

    private void onError(Throwable error) {
        appendPartial();
        TurnStatus status = turns.status(sessionId);
        if (status == null || (!status.isRunning() && !status.isParked())) {
            String code = error instanceof ServiceException serviceError ? serviceError.getCode() : "TURN_ERROR";
            String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            persistError(code, message);
        }
        onPersisted.run();
    }

    private void persistError(String code, String message) {
        if (!errorPersisted.compareAndSet(false, true)) return;
        try {
            store.appendError(sessionId, code, message);
        } catch (RuntimeException ignored) {
        }
    }

    private void clearPartial() {
        synchronized (partialLock) {
            partialText.setLength(0);
            partialReasoning.setLength(0);
        }
    }

    private void appendPartial() {
        String text;
        String reasoning;
        synchronized (partialLock) {
            text = partialText.toString();
            reasoning = partialReasoning.toString();
            partialText.setLength(0);
            partialReasoning.setLength(0);
        }
        if (!text.isEmpty() || !reasoning.isEmpty()) {
            try {
                store.appendPartialReply(sessionId, text, reasoning);
            } catch (RuntimeException ignored) {
            }
        }
    }
}
