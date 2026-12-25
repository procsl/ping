package cn.procsl.ping.boot.ai.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.definition.ToolDefinition;

import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("自动执行工具的事件补发")
class ToolEventManagerTest {

    @Test
    @DisplayName("自动执行时补发工具调用与结果事件，恢复决策时不重复补发")
    void emitsAutoToolEvents() {
        Queue<StreamEvent> events = new ConcurrentLinkedQueue<>();
        ChatResponse response = new ChatResponse(List.of(new Generation(
            AssistantMessage.builder()
                .toolCalls(List.of(new AssistantMessage.ToolCall(
                    "call-1", "function", "getCurrentTime", "{}")))
                .build())));
        ToolResultPart part = ToolResultPart.of(
            new ToolResponseMessage.ToolResponse("call-1", "getCurrentTime", "2026-12-25"));
        ToolResponseMessage toolResponse = ToolResponseMessage.builder()
            .result(part)
            .build();
        ToolExecutionResult result = ToolExecutionResult.builder()
            .conversationHistory(List.of(toolResponse))
            .build();

        ToolCallingManager delegate = new ToolCallingManager() {
            @Override
            public List<ToolDefinition> resolveToolDefinitions(ToolCallingChatOptions chatOptions) {
                return List.of();
            }

            @Override
            public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
                return result;
            }

            @Override
            public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse,
                                                        ToolCallDecisions decisions) {
                return result;
            }
        };
        ToolEventManager manager = new ToolEventManager(delegate, events);

        manager.executeToolCalls(new Prompt("现在几点"), response);

        List<StreamEvent> emitted = List.copyOf(events);
        assertEquals(2, emitted.size());
        assertEquals("llm.tool_call", emitted.get(0).type());
        assertEquals("call-1", emitted.get(0).payload().get("id"));
        assertEquals("getCurrentTime", emitted.get(0).payload().get("name"));
        assertEquals("llm.tool_result", emitted.get(1).type());
        assertEquals("call-1", emitted.get(1).payload().get("id"));
        assertEquals("2026-12-25", emitted.get(1).payload().get("result"));

        events.clear();
        manager.executeToolCalls(new Prompt("现在几点"), response,
            new ToolCallDecisions(List.of(ToolCallDecision.allow("call-1"))));
        assertTrue(events.isEmpty());
    }
}
