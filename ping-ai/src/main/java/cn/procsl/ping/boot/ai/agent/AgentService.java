package cn.procsl.ping.boot.ai.agent;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.part.ReasoningPart;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionMemoryAdvisor;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiPredicate;
import java.util.stream.Collectors;

/**
 * 最小 Agent：对话、工具调用、人工确认、会话上下文。
 *
 * <p>工具执行交给 Spring AI 的 ChatClient 工具循环。确认和次数限制在
 * ToolCallback 包装层完成，避免自己重写循环。</p>
 */
@Slf4j
@Service
public class AgentService {

    private static final String SYSTEM_PROMPT =
        "你是一个简洁的工具型 Agent。需要时调用工具，回答使用中文。";
    private static final int MAX_TOOL_CALLS = 5;

    private final ChatModel chatModel;
    private final SessionMemoryAdvisor memoryAdvisor;
    private final CurrentTimeTool currentTimeTool;

    public AgentService(ChatModel chatModel, SessionService sessions,
                        CurrentTimeTool currentTimeTool) {
        this.chatModel = chatModel;
        this.memoryAdvisor = SessionMemoryAdvisor.builder(sessions).build();
        this.currentTimeTool = currentTimeTool;
    }

    /** 普通对话，自动批准所有工具。 */
    public AgentResult chat(String sessionId, String text) {
        return chat(sessionId, text, (toolCallId, name, arguments) -> ToolDecision.approve());
    }

    /** 普通对话；工具执行前询问确认结果。 */
    public AgentResult chat(String sessionId, String text, ToolConfirmation confirm) {
        List<AssistantMessage.ToolCall> calls = new CopyOnWriteArrayList<>();
        AtomicInteger count = new AtomicInteger();

        ChatResponse response = client(confirm, calls, count)
            .prompt()
            .advisors(spec -> spec
                .param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, sessionId)
                .param(SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY,
                    Map.of("agent", "true")))
            .user(text)
            .call()
            .chatResponse();

        return result(response, calls);
    }

    /** 兼容旧的布尔确认。 */
    public AgentResult chat(String sessionId, String text,
                            BiPredicate<String, String> confirm) {
        return chat(sessionId, text, (toolCallId, name, arguments) ->
            confirm.test(name, arguments) ? ToolDecision.approve() : ToolDecision.deny(null));
    }

    /** 流式对话，自动批准所有工具。 */
    public Flux<AgentEvent> stream(String sessionId, String text) {
        return stream(sessionId, text, (toolCallId, name, arguments) -> ToolDecision.approve());
    }

    /** 流式对话；每个内容增量一个 content 事件，最后一个是 done 事件。 */
    public Flux<AgentEvent> stream(String sessionId, String text, ToolConfirmation confirm) {
        List<AssistantMessage.ToolCall> calls = new CopyOnWriteArrayList<>();
        AtomicInteger count = new AtomicInteger();
        StringBuilder content = new StringBuilder();
        StringBuilder reasoning = new StringBuilder();
        AtomicReference<ChatResponse> last = new AtomicReference<>();

        return client(confirm, calls, count)
            .prompt()
            .advisors(spec -> spec
                .param(SessionMemoryAdvisor.SESSION_ID_CONTEXT_KEY, sessionId)
                .param(SessionMemoryAdvisor.SESSION_METADATA_CONTEXT_KEY,
                    Map.of("agent", "true")))
            .user(text)
            .stream()
            .chatResponse()
            .flatMap(response -> {
                last.set(response);
                List<AgentEvent> events = new ArrayList<>();
                if (response.getResult() != null && response.getResult().getOutput() != null) {
                    AssistantMessage message = response.getResult().getOutput();
                    String contentDelta = message.getText();
                    String reasoningDelta = reasoning(message);
                    if (contentDelta != null && !contentDelta.isEmpty()) {
                        content.append(contentDelta);
                        events.add(AgentEvent.content(contentDelta));
                    }
                    if (reasoningDelta != null && !reasoningDelta.isEmpty()) {
                        reasoning.append(reasoningDelta);
                        events.add(AgentEvent.reasoning(reasoningDelta));
                    }
                }
                return Flux.fromIterable(events);
            })
            .concatWith(Mono.fromSupplier(() ->
                AgentEvent.done(result(content.toString(), reasoning.toString(), calls, last.get()))));
    }

    /** 兼容旧的布尔确认。 */
    public Flux<AgentEvent> stream(String sessionId, String text,
                                   BiPredicate<String, String> confirm) {
        return stream(sessionId, text, (toolCallId, name, arguments) ->
            confirm.test(name, arguments) ? ToolDecision.approve() : ToolDecision.deny(null));
    }

    @SuppressWarnings("removal")
    private ChatClient client(ToolConfirmation confirm,
                              List<AssistantMessage.ToolCall> calls,
                              AtomicInteger count) {
        ToolCallback[] callbacks = Arrays.stream(ToolCallbacks.from(currentTimeTool))
            .map(callback -> (ToolCallback) new GuardedToolCallback(callback, confirm, calls, count))
            .toArray(ToolCallback[]::new);

        return ChatClient.builder(chatModel)
            .defaultSystem(SYSTEM_PROMPT)
            .defaultAdvisors(memoryAdvisor)
            .defaultToolCallbacks(callbacks)
            .build();
    }

    private static AgentResult result(ChatResponse response,
                                      List<AssistantMessage.ToolCall> calls) {
        if (response == null || response.getResult() == null
            || response.getResult().getOutput() == null) {
            return new AgentResult("", "", List.copyOf(calls), null, null);
        }
        AssistantMessage message = response.getResult().getOutput();
        return new AgentResult(
            message.getText(),
            reasoning(message),
            List.copyOf(calls),
            response.getMetadata() == null ? null : response.getMetadata().getUsage(),
            response.getResult().getMetadata() == null
                ? null : response.getResult().getMetadata().getFinishReason());
    }

    private static AgentResult result(String content, String reasoning,
                                      List<AssistantMessage.ToolCall> calls,
                                      ChatResponse last) {
        Usage usage = last == null || last.getMetadata() == null
            ? null : last.getMetadata().getUsage();
        String finishReason = last == null || last.getResult() == null
            || last.getResult().getMetadata() == null
            ? null : last.getResult().getMetadata().getFinishReason();
        return new AgentResult(content, reasoning, List.copyOf(calls), usage, finishReason);
    }

    private static String reasoning(AssistantMessage message) {
        if (message.getReasoning() == null) {
            return null;
        }
        return message.getReasoning().stream()
            .map(ReasoningPart::text)
            .filter(Objects::nonNull)
            .collect(Collectors.joining());
    }

    /** 结果保留模型返回的全部字段。 */
    public record AgentResult(
        String content,
        String reasoning,
        List<AssistantMessage.ToolCall> toolCalls,
        Usage usage,
        String finishReason
    ) {
    }

    /** 工具执行决定：是否执行，以及可选的用户备注。 */
    public record ToolDecision(boolean approved, String message) {

        public static ToolDecision approve() {
            return new ToolDecision(true, null);
        }

        public static ToolDecision approve(String message) {
            return new ToolDecision(true, message);
        }

        public static ToolDecision deny(String message) {
            return new ToolDecision(false, message);
        }
    }

    /** 工具确认回调：工具 id、名称、参数 -> 执行决定。 */
    @FunctionalInterface
    public interface ToolConfirmation {
        ToolDecision confirm(String toolCallId, String name, String arguments);
    }

    /** 流式事件：content、reasoning、done。 */
    public record AgentEvent(
        String type,
        String content,
        String reasoning,
        AgentResult result
    ) {

        public static AgentEvent content(String delta) {
            return new AgentEvent("content", delta, null, null);
        }

        public static AgentEvent reasoning(String delta) {
            return new AgentEvent("reasoning", null, delta, null);
        }

        public static AgentEvent done(AgentResult result) {
            return new AgentEvent("done", null, null, result);
        }
    }

    /** 工具确认与次数限制；真正的工具执行仍由 Spring AI 完成。 */
    private static final class GuardedToolCallback implements ToolCallback {

        private final ToolCallback delegate;
        private final ToolConfirmation confirm;
        private final List<AssistantMessage.ToolCall> calls;
        private final AtomicInteger count;

        private GuardedToolCallback(ToolCallback delegate,
                                    ToolConfirmation confirm,
                                    List<AssistantMessage.ToolCall> calls,
                                    AtomicInteger count) {
            this.delegate = delegate;
            this.confirm = confirm;
            this.calls = calls;
            this.count = count;
        }

        @Override
        public ToolDefinition getToolDefinition() {
            return delegate.getToolDefinition();
        }

        @Override
        public ToolMetadata getToolMetadata() {
            return delegate.getToolMetadata();
        }

        @Override
        public String call(String arguments) {
            return doCall(arguments, null);
        }

        @Override
        public String call(String arguments, ToolContext context) {
            return doCall(arguments, context);
        }

        private String doCall(String arguments, ToolContext context) {
            ToolDefinition definition = delegate.getToolDefinition();
            String toolCallId = UUID.randomUUID().toString();
            calls.add(new AssistantMessage.ToolCall(
                toolCallId, "function", definition.name(), arguments));
            if (count.incrementAndGet() > MAX_TOOL_CALLS) {
                throw new IllegalStateException("工具调用超过上限 " + MAX_TOOL_CALLS);
            }

            ToolDecision decision = confirm.confirm(
                toolCallId, definition.name(), arguments);
            if (decision == null || !decision.approved()) {
                String message = decision == null ? null : decision.message();
                return message == null || message.isBlank()
                    ? "用户拒绝执行工具 " + definition.name()
                    : message;
            }

            String result = context == null
                ? delegate.call(arguments)
                : delegate.call(arguments, context);
            if (decision.message() != null && !decision.message().isBlank()) {
                return result + "\n\n用户备注: " + decision.message();
            }
            return result;
        }
    }
}
