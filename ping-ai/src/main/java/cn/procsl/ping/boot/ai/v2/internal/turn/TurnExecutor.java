package cn.procsl.ping.boot.ai.v2.internal.turn;

import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.permission.PermissionEffect;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.stream.PartialReplyAdvisor;
import cn.procsl.ping.boot.ai.stream.SteerInjectionAdvisor;
import cn.procsl.ping.boot.ai.v2.RuntimeEnvironment;
import org.springaicommunity.session.turn.advisor.TurnAdvisors;
import org.springaicommunity.session.turn.advisor.TurnStatusAdvisor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.client.ChatClientResponse;
import org.springframework.ai.chat.client.advisor.ToolCallingAdvisor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.util.StringUtils;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

public final class TurnExecutor {

    private static final Duration TURN_TIMEOUT = Duration.ofMinutes(30);
    private static final String DEFAULT_SYSTEM_PROMPT = "你是一个简洁的工具型 Agent，需要时调用工具，回答使用中文。";

    private final SessionService sessions;

    public TurnExecutor(SessionService sessions) {
        this.sessions = sessions;
    }

    public Result run(String sessionId, Work work, RuntimeEnvironment context,
                      Sinks.Empty<Void> cancellation, BooleanSupplier cancelledCheck,
                      Supplier<List<Message>> steerSupplier, Consumer<Signal> signals) {
        AtomicReference<String> finishReason = new AtomicReference<>();
        AtomicReference<String> lastUsageKey = new AtomicReference<>();
        AtomicBoolean acceptingSignals = new AtomicBoolean(true);
        Consumer<Signal> guardedSignals = signal -> { if (acceptingSignals.get()) signals.accept(signal); };
        try {
            runStream(sessionId, work, context, cancellation, steerSupplier, guardedSignals, finishReason, lastUsageKey)
                .blockLast(TURN_TIMEOUT);
            return cancelledCheck.getAsBoolean()
                ? Result.cancelled("已取消") : Result.ok(finishReason.get());
        } catch (RuntimeException error) {
            if (cancelledCheck.getAsBoolean()) {
                return Result.cancelled(error.getMessage());
            }
            String code = error instanceof cn.procsl.ping.boot.ai.common.ServiceException serviceError
                ? serviceError.getCode() : "TURN_ERROR";
            String message = error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage();
            return Result.failed(code, message);
        } finally {
            acceptingSignals.set(false);
        }
    }

    private Flux<ChatClientResponse> runStream(String sessionId, Work work, RuntimeEnvironment context,
                                               Sinks.Empty<Void> cancellation, Supplier<List<Message>> steerSupplier,
                                               Consumer<Signal> signals, AtomicReference<String> finishReason,
                                               AtomicReference<String> lastUsageKey) {
        ToolCallingManager baseManager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, metadata) ->
                context.policy().effectOf(call.name(), call.arguments(), metadata) == PermissionEffect.ASK)
            .toolExecutionExceptionProcessor(ToolErrors::format)
            .resolutionFallbackEnabled(false)
            .build();
        ToolCallingManager manager = new GuardedToolCallingManager(baseManager, context.policy(),
            signal -> signals.accept(signal));

        ChatClient chatClient = ChatClient.builder(context.model())
            .defaultSystem(StringUtils.hasText(context.systemPrompt()) ? context.systemPrompt() : DEFAULT_SYSTEM_PROMPT)
            .defaultTools(context.tools())
            .defaultAdvisors(TurnAdvisors.builder(sessions)
                .toolCallingManager(manager)
                .sessionAdvisors(session -> session.compaction(new TurnCountTrigger(20),
                    WindowCompactionStrategy.builder().lastTurns(10).build()))
                .build())
            .defaultAdvisors(ToolCallingAdvisor.builder().toolCallingManager(manager).build())
            .build();

        ChatClient.ChatClientRequestSpec spec = chatClient.prompt();
        if (work.resumeDecisions() != null) {
            spec.advisors(TurnStatusAdvisor.decisions(sessionId, work.resumeDecisions()));
        } else {
            Map<String, Object> metadata = new LinkedHashMap<>();
            if (!work.fileIds().isEmpty()) {
                metadata.put(cn.procsl.ping.boot.ai.media.MediaFileService.FILE_IDS_METADATA, work.fileIds());
            }
            spec.messages(List.of(UserMessage.builder().text(work.text() == null ? "" : work.text())
                .metadata(metadata).build()));
            spec.advisors(SessionAdvisors.session(sessionId));
        }
        spec.advisors(TurnStatusAdvisor.runId(work.runId()));
        Supplier<List<Message>> steers = steerSupplier == null ? List::of : steerSupplier;
        spec.advisors(advisors -> {
            advisors.advisors(new PartialReplyAdvisor(sessions, sessionId));
            advisors.advisors(new SteerInjectionAdvisor(steers));
        });

        return spec.stream().chatClientResponse()
            .doOnNext(response -> consume(response, signals, finishReason, lastUsageKey))
            .takeUntilOther(cancellation.asMono());
    }

    private void consume(ChatClientResponse response, Consumer<Signal> signals,
                         AtomicReference<String> finishReason, AtomicReference<String> lastUsageKey) {
        ChatResponse chat = response.chatResponse();
        if (chat == null || chat.getResults().isEmpty() || chat.getResult() == null
                || chat.getResult().getOutput() == null) {
            return;
        }
        Generation generation = chat.getResult();
        AssistantMessage output = generation.getOutput();
        var generationMetadata = generation.getMetadata();
        if (generationMetadata != null && StringUtils.hasText(generationMetadata.getFinishReason())) {
            finishReason.set(generationMetadata.getFinishReason());
        }
        if (StringUtils.hasText(output.getText())) {
            signals.accept(Signal.text(output.getText()));
        }
        if (output.getReasoning() != null) {
            String reasoning = output.getReasoning().stream().map(part -> part.text())
                .filter(Objects::nonNull).reduce("", (left, right) -> left + right);
            if (StringUtils.hasText(reasoning)) signals.accept(Signal.reasoning(reasoning));
        }
        var responseMetadata = chat.getMetadata();
        if (responseMetadata != null && responseMetadata.getUsage() != null) {
            var usage = responseMetadata.getUsage();
            if (usage.getTotalTokens() != null && usage.getTotalTokens() > 0) {
                String key = usage.getPromptTokens() + ":" + usage.getCompletionTokens() + ":" + usage.getTotalTokens();
                if (!key.equals(lastUsageKey.getAndSet(key))) {
                    signals.accept(Signal.usage(usage.getPromptTokens(), usage.getCompletionTokens(), usage.getTotalTokens()));
                }
            }
        }
    }

    public record Work(String text, List<String> fileIds, ToolCallDecisions resumeDecisions,
                       List<PermissionRule> extraRules, String runId) {
        public Work {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            extraRules = extraRules == null ? List.of() : List.copyOf(extraRules);
        }

        public static Work start(String text, List<String> fileIds, List<PermissionRule> extraRules, String runId) {
            return new Work(text, fileIds, null, extraRules, runId);
        }

        public static Work resume(ToolCallDecisions decisions, String runId) {
            return new Work(null, List.of(), decisions, List.of(), runId);
        }
    }

    public record Result(String outcome, String finishReason, String errorCode, String errorMessage) {
        public static final String OK = "OK";
        public static final String FAILED = "FAILED";
        public static final String CANCELLED = "CANCELLED";

        public boolean ok() {
            return OK.equals(outcome);
        }

        public static Result ok(String finishReason) {
            return new Result(OK, finishReason, null, null);
        }

        public static Result failed(String code, String message) {
            return new Result(FAILED, null, code, message);
        }

        public static Result cancelled(String reason) {
            return new Result(CANCELLED, null, null, reason);
        }
    }

    public record Signal(String type, Object body) {
        public static final String TEXT = "TEXT";
        public static final String REASONING = "REASONING";
        public static final String TOOL_CALL = "TOOL_CALL";
        public static final String TOOL_RESULT = "TOOL_RESULT";
        public static final String USAGE = "USAGE";

        public static Signal text(String text) {
            return new Signal(TEXT, new Text(text));
        }

        public static Signal reasoning(String text) {
            return new Signal(REASONING, new Text(text));
        }

        public static Signal toolCall(String id, String name, String arguments) {
            return new Signal(TOOL_CALL, new ToolCallData(id, name, arguments));
        }

        public static Signal toolResult(String id, String name, String output, boolean error) {
            return new Signal(TOOL_RESULT, new ToolResultData(id, name, output, error));
        }

        public static Signal usage(Integer prompt, Integer completion, Integer total) {
            return new Signal(USAGE, new UsageData(prompt, completion, total));
        }

        public record Text(String text) {
        }

        public record ToolCallData(String id, String name, String arguments) {
        }

        public record ToolResultData(String id, String name, String output, boolean error) {
        }

        public record UsageData(Integer prompt, Integer completion, Integer total) {
        }
    }
}
