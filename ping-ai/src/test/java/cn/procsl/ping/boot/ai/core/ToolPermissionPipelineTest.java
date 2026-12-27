package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.tool.ToolEventManager;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallConfirmationRequiredException;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import reactor.core.Disposable;
import reactor.core.publisher.Sinks;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("权限策略在 Spring AI 原生工具管线中的执行与恢复")
class ToolPermissionPipelineTest {

    private SampleTools tools;
    private Prompt prompt;

    @BeforeEach
    void setUp() {
        tools = new SampleTools();
        ToolCallback[] callbacks = ToolCallbacks.from(tools);
        ToolCallingChatOptions options = ToolCallingChatOptions.builder()
            .toolCallbacks(List.of(callbacks))
            .build();
        prompt = new Prompt(List.of(new UserMessage("执行操作")), options);
    }

    @Test
    @DisplayName("ASK 走框架确认暂停，恢复时批准执行、拒绝不执行")
    void askUsesFrameworkConfirmationAndResume() {
        ToolPermissionPolicy policy = new ToolPermissionPolicy(List.of(),
            Map.of("shell", true));
        ToolCallingManager delegate = ToolCallingManager.builder()
            .toolCallConfirmationPolicy(policy.asConfirmationPolicy())
            .toolExecutionExceptionProcessor(ToolErrors::format)
            .build();
        List<StreamEvent> events = new CopyOnWriteArrayList<>();
        Sinks.Many<StreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        Disposable subscription = sink.asFlux().subscribe(events::add);
        try {
            ToolEventManager manager = new ToolEventManager(delegate, sink, policy);
            ChatResponse response = responseOf(call("c1", "shell", "{\"command\":\"ls\"}"));

            assertThrows(ToolCallConfirmationRequiredException.class,
                () -> manager.executeToolCalls(prompt, response));
            assertEquals(0, tools.commands.size(), "暂停时任何命令都未执行");

            ToolExecutionResult allowed = manager.executeToolCalls(prompt, response,
                ToolCallDecisions.of(ToolCallDecision.allow("c1")));
            assertEquals(List.of("ls"), tools.commands);
            assertEquals("\"ran:ls\"", lastResponses(allowed).get(0).responseData());

            ToolExecutionResult denied = manager.executeToolCalls(prompt, response,
                ToolCallDecisions.of(ToolCallDecision.deny("c1", "用户拒绝")));
            assertEquals(List.of("ls"), tools.commands, "拒绝决定不会执行工具");
            assertEquals("用户拒绝", lastResponses(denied).get(0).responseData());
        } finally {
            subscription.dispose();
        }
    }

    @Test
    @DisplayName("DENY 前置拦截不执行也不触发审批，混合批次顺序配对且恢复路径同样拦截")
    void denyShortCircuitsEvenOnResumeAndPreservesOrder() {
        List<PermissionRule> rules = List.of(
            PermissionRule.of("read", "secret*", "deny"),
            PermissionRule.of("shell", "*", "allow"));
        ToolPermissionPolicy policy = new ToolPermissionPolicy(rules,
            Map.of("shell", true, "read", true));

        ToolCallingManager delegate = ToolCallingManager.builder()
            .toolCallConfirmationPolicy(policy.asConfirmationPolicy())
            .toolExecutionExceptionProcessor(ToolErrors::format)
            .build();
        List<StreamEvent> events = new CopyOnWriteArrayList<>();
        Sinks.Many<StreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        Disposable subscription = sink.asFlux().subscribe(events::add);
        try {
            ToolEventManager manager = new ToolEventManager(delegate, sink, policy);
            ChatResponse response = responseOf(
                call("c1", "read", "{\"path\":\"secret.env\"}"),
                call("c2", "shell", "{\"command\":\"ok\"}"),
                call("c3", "read", "{\"path\":\"secret2\"}"));

            ToolExecutionResult result = manager.executeToolCalls(prompt, response);
            List<ToolResponseMessage.ToolResponse> responses = lastResponses(result);
            assertEquals(3, responses.size());
            assertEquals("c1", responses.get(0).id());
            assertEquals("c2", responses.get(1).id());
            assertEquals("c3", responses.get(2).id());
            assertEquals("\"ran:ok\"", responses.get(1).responseData());
            assertTrue(responses.get(0).responseData().contains("deny 规则命中"));
            assertFalse(ToolErrors.isError(responses.get(0).responseData()));
            assertEquals(1, tools.commands.size());
            assertEquals(0, tools.paths.size(), "deny 文件读取一次都没执行");
            assertEquals(3, countType(events, "llm.tool_call"));
            assertEquals(3, countType(events, "llm.tool_result"));

            ToolExecutionResult resumed = manager.executeToolCalls(prompt, response,
                new ToolCallDecisions(List.of(
                    ToolCallDecision.allow("c1"),
                    ToolCallDecision.allow("c2"),
                    ToolCallDecision.allow("c3"))));
            assertEquals(0, tools.paths.size(), "即使恢复决定批准，deny 规则依然不可绕过");
            assertEquals(3, lastResponses(resumed).size());
        } finally {
            subscription.dispose();
        }
    }

    @Test
    @DisplayName("全 DENY 批次完全不调用底层 ToolCallingManager，原有双参构造兼容")
    void allDeniedBatchDoesNotTouchDelegateAndLegacyConstructorWorks() {
        ToolPermissionPolicy policy = new ToolPermissionPolicy(
            List.of(PermissionRule.of("*", "*", "deny")), Map.of());
        CountingDelegate counting = new CountingDelegate();
        Sinks.Many<StreamEvent> sink = Sinks.many().multicast().onBackpressureBuffer();
        ToolEventManager manager = new ToolEventManager(counting, sink, policy);

        ChatResponse response = responseOf(
            call("c1", "shell", "{\"command\":\"a\"}"),
            call("c2", "shell", "{\"command\":\"b\"}"));
        ToolExecutionResult result = manager.executeToolCalls(prompt, response);
        assertEquals(0, counting.invocations);
        assertEquals(2, lastResponses(result).size());

        ToolEventManager legacy = new ToolEventManager(counting, sink);
        ToolExecutionResult legacyResult = legacy.executeToolCalls(prompt,
            responseOf(call("c3", "shell", "{\"command\":\"c\"}")));
        assertEquals(1, counting.invocations);
        assertEquals("delegate-ran", lastResponses(legacyResult).get(0).responseData());
    }

    private static long countType(List<StreamEvent> events, String type) {
        return events.stream().filter(e -> type.equals(e.type())).count();
    }

    private static AssistantMessage.ToolCall call(String id, String name, String args) {
        return new AssistantMessage.ToolCall(id, "function", name, args);
    }

    private static ChatResponse responseOf(AssistantMessage.ToolCall... calls) {
        AssistantMessage message = AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(calls))
            .build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    private static List<ToolResponseMessage.ToolResponse> lastResponses(ToolExecutionResult result) {
        List<ToolResponseMessage.ToolResponse> all = new ArrayList<>();
        for (int i = result.conversationHistory().size() - 1; i >= 0; i--) {
            if (result.conversationHistory().get(i) instanceof ToolResponseMessage trm) {
                return trm.getResponses();
            }
        }
        return all;
    }

    static final class SampleTools {
        final List<String> commands = new ArrayList<>();
        final List<String> paths = new ArrayList<>();

        @Tool(name = "shell", description = "执行测试命令")
        public String runCmd(@ToolParam(description = "命令") String command) {
            commands.add(command);
            return "ran:" + command;
        }

        @Tool(name = "read", description = "读取测试文件")
        public String readFile(@ToolParam(description = "路径") String path) {
            paths.add(path);
            return "read:" + path;
        }
    }

    private static final class CountingDelegate implements ToolCallingManager {
        int invocations;

        @Override
        public List<org.springframework.ai.tool.definition.ToolDefinition> resolveToolDefinitions(
                ToolCallingChatOptions chatOptions) {
            return List.of();
        }

        @Override
        public ToolExecutionResult executeToolCalls(Prompt prompt, ChatResponse chatResponse) {
            invocations++;
            List<ToolResponseMessage.ToolResponse> responses = new ArrayList<>();
            for (AssistantMessage.ToolCall c : chatResponse.getResult().getOutput().getToolCalls()) {
                responses.add(new ToolResponseMessage.ToolResponse(c.id(), c.name(), "delegate-ran"));
            }
            ToolResponseMessage trm = ToolResponseMessage.builder().responses(responses).build();
            return ToolExecutionResult.builder()
                .conversationHistory(List.of(trm))
                .returnDirect(false)
                .build();
        }
    }
}
