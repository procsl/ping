package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.tool.ToolEventManager;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;
import reactor.core.Disposable;
import reactor.core.publisher.Sinks;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

@DisplayName("工具事件实时发出")
class ToolEventManagerTest {

    private final ChatResponse response = new ChatResponse(List.of(new Generation(
        AssistantMessage.builder()
            .toolCalls(List.of(
                new AssistantMessage.ToolCall("call-1", "function", "sampleTool", "{}")))
            .build())));
    private final ToolExecutionResult result = toolResult("2026-12-25");

    @Test
    @DisplayName("自动执行在调用工具前发出 llm.tool_call，执行后发出 llm.tool_result")
    void emitsCallBeforeExecutionAndResultAfter() {
        List<StreamEvent> emitted = new CopyOnWriteArrayList<>();
        Sinks.Many<StreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        Disposable subscription = sink.asFlux().subscribe(emitted::add);
        try {
            ToolCallingManager delegate = new StubManager() {
                @Override
                public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
                    assertEquals(1, emitted.size(), "工具执行前应先发出 llm.tool_call");
                    assertEquals("llm.tool_call", emitted.get(0).type());
                    return result;
                }
            };
            new ToolEventManager(delegate, sink)
                .executeToolCalls(new Prompt("现在几点"), response);

            assertEquals(2, emitted.size());
            assertEquals("call-1", emitted.get(0).payload().get("id"));
            assertEquals("sampleTool", emitted.get(0).payload().get("name"));
            assertEquals("llm.tool_result", emitted.get(1).type());
            assertEquals("call-1", emitted.get(1).payload().get("id"));
            assertEquals("2026-12-25", emitted.get(1).payload().get("result"));
        } finally {
            subscription.dispose();
        }
    }

    @Test
    @DisplayName("需要审批暂停时发出的 llm.tool_call 不重复补发")
    void emitsSingleCallWhenPausedForApproval() {
        List<StreamEvent> emitted = new CopyOnWriteArrayList<>();
        Sinks.Many<StreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        Disposable subscription = sink.asFlux().subscribe(emitted::add);
        try {
            ToolCallingManager delegate = new StubManager() {
                @Override
                public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
                    throw new ToolCallConfirmationRequiredException(List.of("call-1"));
                }
            };
            assertThrows(ToolCallConfirmationRequiredException.class, () ->
                new ToolEventManager(delegate, sink)
                    .executeToolCalls(new Prompt("现在几点"), response));

            assertEquals(1, emitted.size());
            assertEquals("llm.tool_call", emitted.get(0).type());
        } finally {
            subscription.dispose();
        }
    }

    @Test
    @DisplayName("恢复决策时不重复补发调用，执行完立即发出结果")
    void emitsResultOnlyOnDecisionResume() {
        List<StreamEvent> emitted = new CopyOnWriteArrayList<>();
        Sinks.Many<StreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        Disposable subscription = sink.asFlux().subscribe(emitted::add);
        try {
            new ToolEventManager(new StubManager(), sink)
                .executeToolCalls(new Prompt("现在几点"), response,
                    new ToolCallDecisions(List.of(ToolCallDecision.allow("call-1"))));

            assertEquals(1, emitted.size());
            assertEquals("llm.tool_result", emitted.get(0).type());
            assertEquals("2026-12-25", emitted.get(0).payload().get("result"));
        } finally {
            subscription.dispose();
        }
    }

    private ToolExecutionResult toolResult(String text) {
        ToolResultPart part = ToolResultPart.of(
            new ToolResponseMessage.ToolResponse("call-1", "sampleTool", text));
        ToolResponseMessage toolResponse = ToolResponseMessage.builder()
            .result(part)
            .build();
        return ToolExecutionResult.builder()
            .conversationHistory(List.of(toolResponse))
            .build();
    }

    private static class StubManager implements ToolCallingManager {
        @Override
        public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
            return List.of();
        }

        @Override
        public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
            throw new IllegalStateException("not used");
        }

        @Override
        public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse,
                                                    ToolCallDecisions decisions) {
            return ToolExecutionResult.builder()
                .conversationHistory(List.of(ToolResponseMessage.builder()
                    .result(ToolResultPart.of(
                        new ToolResponseMessage.ToolResponse("call-1", "sampleTool", "2026-12-25")))
                    .build()))
                .build();
        }
    }
}
