package cn.procsl.ping.boot.ai.v2.internal.runtime;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.v2.internal.store.SessionStore;
import cn.procsl.ping.boot.ai.v2.output.PendingApproval;
import cn.procsl.ping.boot.ai.v2.output.StreamEvent;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.chat.client.ChatClientRequest;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisor;
import org.springframework.ai.chat.client.advisor.api.StreamAdvisorChain;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.session.SessionEvent;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;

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
    private final Object partialLock = new Object();
    private final StringBuilder partialText = new StringBuilder();
    private final StringBuilder partialReasoning = new StringBuilder();
    private final AtomicReference<String> finishReason = new AtomicReference<>();
    private final AtomicReference<String> lastUsageKey = new AtomicReference<>();

    public TurnStreamAdvisor(String sessionId, String turnId, SessionStore store,
                             TurnService turns, SessionStreams streams) {
        this.sessionId = sessionId;
        this.turnId = turnId;
        this.store = store;
        this.turns = turns;
        this.streams = streams;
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
                return Flux.empty();
            });
    }

    public void clearPartial() {
        synchronized (partialLock) {
            partialText.setLength(0);
            partialReasoning.setLength(0);
        }
    }

    private void consume(ChatClientResponse response) {
        ChatResponse chat = response.chatResponse();
        Generation generation = chat == null ? null : chat.getResult();
        if (generation == null || generation.getOutput() == null) {
            return;
        }
        AssistantMessage output = generation.getOutput();
        var generationMetadata = generation.getMetadata();
        if (generationMetadata != null && StringUtils.hasText(generationMetadata.getFinishReason())) {
            finishReason.set(generationMetadata.getFinishReason());
        }
        if (StringUtils.hasText(output.getText())) {
            String text = output.getText();
            synchronized (partialLock) {
                partialText.append(text);
            }
            emit(StreamEvent.TEXT_DELTA, new StreamEvent.TextDelta(text));
        }
        if (output.getReasoning() != null) {
            String reasoning = output.getReasoning().stream().map(part -> part.text())
                .filter(Objects::nonNull).reduce("", (left, right) -> left + right);
            if (StringUtils.hasText(reasoning)) {
                synchronized (partialLock) {
                    partialReasoning.append(reasoning);
                }
                emit(StreamEvent.REASONING_DELTA, new StreamEvent.ReasoningDelta(reasoning));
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
                    emit(StreamEvent.USAGE, new StreamEvent.UsageData(usage.getPromptTokens(),
                        usage.getCompletionTokens(), usage.getTotalTokens()));
                }
            }
        }
    }

    private void onComplete() {
        TurnStatus status = turns.status(sessionId);
        if (status != null && status.isParked()) {
            SessionEvent pending = turns.pendingQuestion(sessionId);
            if (pending == null) {
                emit(StreamEvent.ERROR, new StreamEvent.ErrorData("APPROVAL_MISSING", "缺少待审批问题"));
                return;
            }
            PendingApproval view = PendingApproval.from(pending.getId(), ToolConfirmationQuestion.from(pending));
            emit(StreamEvent.APPROVAL_REQUIRED, new StreamEvent.ApprovalData(view.questionId(), view.calls()));
            return;
        }
        StopReason reason = status == null ? null : status.stopReason();
        if (reason == StopReason.STOPPED || reason == StopReason.CANCELLED) {
            appendPartial();
            emit(StreamEvent.CANCELLED, new StreamEvent.ReasonData(reason.name()));
            return;
        }
        if (reason == StopReason.ERROR) {
            appendPartial();
            emit(StreamEvent.ERROR, new StreamEvent.ErrorData("TURN_ERROR", "回合异常结束"));
            return;
        }
        emit(StreamEvent.DONE, new StreamEvent.DoneData(finishReason.get()));
    }

    private void onCancel() {
        appendPartial();
        TurnStatus status = turns.status(sessionId);
        StopReason stop = status == null ? null : status.stopReason();
        String reason = stop != null ? stop.name() : "CANCELLED";
        emit(StreamEvent.CANCELLED, new StreamEvent.ReasonData(reason));
    }

    private void onError(Throwable error) {
        appendPartial();
        String code = error instanceof ServiceException serviceError ? serviceError.getCode() : "TURN_ERROR";
        String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
        try {
            store.appendError(sessionId, code, message);
        } catch (RuntimeException ignored) {
        }
        emit(StreamEvent.ERROR, new StreamEvent.ErrorData(code, message));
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

    private void emit(String type, Object payload) {
        @SuppressWarnings("unchecked")
        StreamEvent<Object> event = new StreamEvent<>(type, sessionId, turnId, payload);
        streams.publish(sessionId, event);
    }

    public void onToolCall(String name, String arguments) {
        clearPartial();
        emit(StreamEvent.TOOL_CALL, new StreamEvent.ToolCallData(null, name, arguments));
    }

    public void onToolResult(String name, String output) {
        String raw = output == null ? "" : output;
        emit(StreamEvent.TOOL_RESULT, new StreamEvent.ToolResultData(null, name,
            ToolErrors.strip(raw), ToolErrors.isError(raw)));
    }
}
