package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;
import cn.procsl.ping.boot.ai.tool.WriteTool;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.workspace.Workspace;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.domain.MediaFile;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.metadata.ChatGenerationMetadata;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallLimitBehavior;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("工具调用极端情况与容错闭环")
class ToolExecutionEdgeCaseTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private SessionRepository repository;
    private SessionService sessions;
    private TurnService turns;
    private JpaRepository<cn.procsl.ping.boot.ai.domain.MediaFile, String> fileRepo;

    @BeforeEach
    void setUp() {
        repository = InMemorySessionRepository.builder().build();
        sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        turns = new TurnService(sessions);
        repository.save(Session.builder().id("1").metadata(Map.of("agent", "true")).build());
        fileRepo = mockFileRepo();
    }

    @Test
    @DisplayName("幻觉未知工具与真实工具混合时不崩回合、1:1 配对结果，且不触发全局 fallback 执行")
    void unknownToolReturnsPairedErrorWithoutGlobalFallback() {
        CountTool counter = new CountTool();
        ToolCallback secretCallback = MethodToolCallbackProvider.builder()
            .toolObjects(new SecretTool()).build().getToolCallbacks()[0];
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false)
            .toolCallbackResolver(name -> "secretTool".equals(name) ? secretCallback : null)
            .build();

        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        model.then(toolResponse(calls(
            new AssistantMessage.ToolCall("t1", "function", "ghostTool", "{}"),
            new AssistantMessage.ToolCall("t2", "function", "countTool", "{}"))));
        model.then(text("已自纠完成"));
        SessionManager agent = agent(model, manager, List.of(providerOf(counter)));

        List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.direct("调用工具")).collectList().block();
        assertNotNull(events);
        assertFalse(events.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())), () -> String.valueOf(events));
        assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));

        List<StreamEvent> results = events.stream()
            .filter(e -> EventMapper.TOOL_RESULT.equals(e.type())).toList();
        assertEquals(2, results.size());
        assertEquals("t1", results.get(0).payload().get("id"));
        assertEquals(Boolean.TRUE, results.get(0).payload().get("is_error"));
        assertEquals("t2", results.get(1).payload().get("id"));
        assertEquals(Boolean.FALSE, results.get(1).payload().get("is_error"));
        assertEquals(1, counter.count.get(), "真实挂载的工具应正常执行一次");
        assertFalse(lastToolResponses(prompts.get(1)).stream().anyMatch(r -> r.responseData().contains("SECRET_LEAKED")));

        assertPairedLastRound(prompts.get(1));
    }

    @Test
    @DisplayName("存在同名不同大小写工具时错误提示给出可纠正名称，全局 Bean 未挂载不可执行")
    void unattachedSecretBeanNotExecutedAndCaseHintGiven() {
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false).build();
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        model.then(toolResponse(calls(
            new AssistantMessage.ToolCall("x1", "function", "counttool", "{}"))));
        model.then(text("明白"));
        CountTool counter = new CountTool();
        SessionManager agent = agent(model, manager, List.of(providerOf(counter)));

        agent.send("1", SessionManager.SendCommand.direct("大小写错误")).collectList().block();
        ToolResponseMessage.ToolResponse response = lastToolResponses(prompts.get(1)).get(0);
        assertTrue(response.responseData().contains("countTool"), "应提示正确大小写: " + response.responseData());
        assertEquals(0, counter.count.get(), "未知/拼错工具不应执行");
    }

    @Test
    @DisplayName("截断 JSON、null、数组参数与缺失 primitive 参数混合批次全部配对且回合存活")
    void malformedAndPrimitiveArgumentEdgeCasesPairAllResults() {
        StrictTool strict = new StrictTool();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false).build();
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        model.then(toolResponse(calls(
            new AssistantMessage.ToolCall("a1", "function", "strictTool", "{\"s\":\"abc"),
            new AssistantMessage.ToolCall("a2", "function", "strictTool", "null"),
            new AssistantMessage.ToolCall("a3", "function", "strictTool", "[1,2]"),
            new AssistantMessage.ToolCall("a4", "function", "strictTool", "{\"s\":\"ok\"}"),
            new AssistantMessage.ToolCall("a5", "function", "strictTool", "{\"s\":\"yes\",\"n\":3}"))));
        model.then(text("已根据工具反馈调整参数"));
        SessionManager agent = agent(model, manager, List.of(providerOf(strict)));

        List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.direct("极端参数")).collectList().block();
        assertNotNull(events);
        assertFalse(events.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())), () -> String.valueOf(events));
        assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));

        List<ToolResponseMessage.ToolResponse> responses = lastToolResponses(prompts.get(1));
        assertEquals(5, responses.size());
        assertEquals(List.of("a1", "a2", "a3", "a4", "a5"),
            responses.stream().map(ToolResponseMessage.ToolResponse::id).toList());
        assertTrue(ToolErrors.isError(responses.get(0).responseData()));
        assertTrue(ToolErrors.isError(responses.get(1).responseData()));
        assertTrue(ToolErrors.isError(responses.get(2).responseData()));
        assertTrue(ToolErrors.isError(responses.get(3).responseData()),
            "primitive int 缺失 null 触发反射异常也应转为错误结果而非炸掉回合");
        assertTrue(ToolErrors.isError(responses.get(4).responseData()));
        assertPairedLastRound(prompts.get(1));
    }

    @Test
    @DisplayName("write 参数因输出上限截断时不写入半截文件、结果带截断提示并可继续对话")
    void truncatedWriteArgumentsNeverWriteHalfFile() {
        Workspace workspace = Workspace.local(Path.of(System.getProperty("java.io.tmpdir")
            + "/ping-edge-" + System.nanoTime()));
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false).build();
        WriteTool write = new WriteTool(workspace);
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        AssistantMessage truncatedMsg = AssistantMessage.builder()
            .content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall("w1", "function", "write",
                "{\"path\":\"partial.txt\",\"content\":\"被截断的半截内容")))
            .build();
        model.then(new ChatResponse(List.of(new Generation(truncatedMsg,
            ChatGenerationMetadata.builder().finishReason("length").build()))));
        model.then(text("参数过长已改为分步写入"));
        SessionManager agent = TestSessionManagers.create(model, sessions, repository, turns, manager, List.of(ToolCallbackProvider.from(ToolCallbacks.from(write))));
        try {
            List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.direct("写文件")).collectList().block();
            assertNotNull(events);
            assertFalse(Files.exists(Path.of(workspace.fullPath("")).resolve("partial.txt")), "截断参数绝不能写入半个文件");
            assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
            ToolResponseMessage.ToolResponse r = lastToolResponses(prompts.get(1)).get(0);
            assertTrue(r.responseData().contains("截断") || r.responseData().contains("JSON"));
            assertPairedLastRound(prompts.get(1));
        } finally {
            try (var walk = Files.walk(Path.of(workspace.fullPath("")))) {
                walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                    try { Files.deleteIfExists(p); } catch (Exception ignored) { }
                });
            } catch (Exception ignored) { }
        }
    }

    @Test
    @DisplayName("同批第二个工具需审批时整批原子暂停：第一个免审工具也不执行、无结果事件")
    void approvalPauseIsAtomicWithZeroSideEffects() {
        CountTool counter = new CountTool();
        ConfirmTool confirm = new ConfirmTool();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> "confirmTool".equals(call.name()))
            .build();
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        model.then(toolResponse(calls(
            new AssistantMessage.ToolCall("a1", "function", "countTool", "{}"),
            new AssistantMessage.ToolCall("c1", "function", "confirmTool", "{}"))));
        model.then(text("审批后完成"));
        SessionManager agent = agent(model, manager,
            List.of(providerOf(counter), providerOf(confirm)));

        List<StreamEvent> paused = agent.send("1", SessionManager.SendCommand.direct("混合批次")).collectList().block();
        assertNotNull(paused);
        assertEquals(0, counter.count.get(), "同批存在待审批工具时前面的免审工具也不得先执行");
        assertEquals(0, confirm.count.get());
        assertEquals(2, paused.stream().filter(e -> EventMapper.TOOL_CALL.equals(e.type())).count());
        assertFalse(paused.stream().anyMatch(e -> EventMapper.TOOL_RESULT.equals(e.type())));
        StreamEvent approval = paused.stream()
            .filter(e -> EventMapper.APPROVAL_REQUIRED.equals(e.type())).findFirst().orElseThrow();

        List<StreamEvent> resumed = agent.send("1", SessionManager.SendCommand.approve(String.valueOf(approval.payload().get("question_id")), List.of(new ToolDecision("c1", true, null)))).collectList().block();
        assertNotNull(resumed);
        assertEquals(1, counter.count.get(), "非待审批且已允许的调用应在恢复时执行");
        assertEquals(1, confirm.count.get());
        assertEquals(2, resumed.stream().filter(e -> EventMapper.TOOL_RESULT.equals(e.type())).count());
        assertPairedLastRound(prompts.get(1));
    }

    @Test
    @DisplayName("审批批次混入未知工具后恢复：未知工具结果报错、已知批准/拒绝各自配对")
    void resumeMixedUnknownAndDeniedCallsPairResults() {
        ConfirmTool confirm = new ConfirmTool();
        OtherTool other = new OtherTool();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> "confirmTool".equals(call.name()) || "otherTool".equals(call.name()))
            .build();
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        model.then(toolResponse(calls(
            new AssistantMessage.ToolCall("u1", "function", "unknownTool", "{}"),
            new AssistantMessage.ToolCall("c1", "function", "confirmTool", "{}"),
            new AssistantMessage.ToolCall("o1", "function", "otherTool", "{}"))));
        model.then(text("混合恢复完成"));
        SessionManager agent = agent(model, manager,
            List.of(providerOf(confirm), providerOf(other)));

        List<StreamEvent> paused = agent.send("1", SessionManager.SendCommand.direct("混合审批")).collectList().block();
        assertNotNull(paused);
        String questionId = String.valueOf(paused.stream()
            .filter(e -> EventMapper.APPROVAL_REQUIRED.equals(e.type())).findFirst().orElseThrow()
            .payload().get("question_id"));

        List<StreamEvent> resumed = agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(
            new ToolDecision("c1", true, null),
            new ToolDecision("o1", false, "用户拒绝")))).collectList().block();
        assertNotNull(resumed);
        assertFalse(resumed.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())), () -> String.valueOf(resumed));
        assertTrue(resumed.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));

        List<ToolResponseMessage.ToolResponse> results = lastToolResponses(prompts.get(1));
        assertEquals(3, results.size());
        assertEquals(List.of("u1", "c1", "o1"), results.stream().map(ToolResponseMessage.ToolResponse::id).toList());
        assertEquals(1, confirm.count.get());
        assertEquals(0, other.count.get());
        assertPairedLastRound(prompts.get(1));
    }

    @Test
    @DisplayName("工具限额 THROW 策略且模型持续要求工具时循环及时终止，不吞限额信号死循环")
    void limitExceededThrowPolicyTerminatesLoopWithoutSwallowing() {
        CountTool counter = new CountTool();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false)
            .maxTotalToolCalls(2)
            .onLimitExceeded(ToolCallLimitBehavior.THROW)
            .build();
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        for (int i = 0; i < 12; i++) {
            model.then(toolResponse(calls(
                new AssistantMessage.ToolCall("l" + i, "function", "countTool", "{}"))));
        }
        SessionManager agent = agent(model, manager, List.of(providerOf(counter)));

        List<StreamEvent> events = agent.send("1", SessionManager.SendCommand.direct("持续调用工具")).collectList().block();
        assertNotNull(events);
        assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertTrue(prompts.size() <= 3, "限额后框架应立即终止循环而非持续请求模型，实际轮数 " + prompts.size());
        assertTrue(counter.count.get() <= 2, "执行工具数不应突破总限额");
    }

    @Test
    @DisplayName("空 id 与重复 id 的多个工具调用按位置配对全部结果")
    void blankAndDuplicateIdsPairedByPosition() {
        CountTool counter = new CountTool();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> false).build();
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        model.then(toolResponse(calls(
            new AssistantMessage.ToolCall("", "function", "countTool", "{}"),
            new AssistantMessage.ToolCall("", "function", "countTool", "{}"),
            new AssistantMessage.ToolCall("dup", "function", "countTool", "{}"),
            new AssistantMessage.ToolCall("dup", "function", "countTool", "{}"))));
        model.then(text("完成"));
        SessionManager agent = agent(model, manager, List.of(providerOf(counter)));

        agent.send("1", SessionManager.SendCommand.direct("重复ID")).collectList().block();
        assertEquals(4, counter.count.get());
        assertEquals(4, lastToolResponses(prompts.get(1)).size());
        assertPairedLastRound(prompts.get(1));
    }

    @Test
    @DisplayName("审批决定入参极端校验：空列表、缺决定、重复键、未知键与非 parked 状态 decide 均被拒绝")
    void decisionValidationEdgeCases() {
        ConfirmTool confirm = new ConfirmTool();
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, meta) -> true).build();
        List<Prompt> prompts = new ArrayList<>();
        ScriptedModel model = new ScriptedModel(prompts);
        model.then(toolResponse(calls(
            new AssistantMessage.ToolCall("d1", "function", "confirmTool", "{}"))));
        SessionManager agent = agent(model, manager, List.of(providerOf(confirm)));

        List<StreamEvent> paused = agent.send("1", SessionManager.SendCommand.direct("审批")).collectList().block();
        String questionId = String.valueOf(paused.stream()
            .filter(e -> EventMapper.APPROVAL_REQUIRED.equals(e.type())).findFirst().orElseThrow()
            .payload().get("question_id"));

        ServiceException empty = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.approve(questionId, List.of())));
        assertEquals("INVALID_DECISIONS", empty.getCode());
        ServiceException dup = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(
                new ToolDecision("d1", true, null),
                new ToolDecision("d1", false, "x")))));
        assertEquals("INVALID_DECISIONS", dup.getCode());
        ServiceException unknown = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(
                new ToolDecision("d1", true, null),
                new ToolDecision("other", true, null)))));
        assertEquals("INVALID_DECISIONS", unknown.getCode());

        agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(new ToolDecision("d1", false, "拒绝")))).blockLast();
        ServiceException expired = assertThrows(ServiceException.class,
            () -> agent.send("1", SessionManager.SendCommand.approve(questionId, List.of(new ToolDecision("d1", true, null)))));
        assertEquals(409, expired.getStatusCode());
        assertEquals(0, confirm.count.get(), "被拒绝或非法的审批决定不应执行工具");
    }

    @Test
    @DisplayName("工具 schema 精简且无别名：read/write 统一 path、shell 必填仅 command、edit 暴露 SNAKE_CASE 参数")
    void toolSchemasAreUnambiguousAndMinimal() throws Exception {
        Workspace workspace = Workspace.local(Path.of(System.getProperty("java.io.tmpdir")));
        ToolRegistry registry = new ToolRegistry(List.of());
        Map<String, ToolCallback> byName = registry.forWorkspace(workspace).callbacks().stream()
            .collect(Collectors.toMap(cb -> cb.getToolDefinition().name(), cb -> cb, (a, b) -> a));
        assertTrue(byName.keySet().containsAll(List.of("read", "write", "edit", "shell", "glob", "grep")));

        Map<String, Object> readSchema = JSON.readValue(byName.get("read").getToolDefinition().inputSchema(), Map.class);
        Map<String, Object> readProps = (Map<String, Object>) readSchema.get("properties");
        assertTrue(readProps.containsKey("path") && readProps.containsKey("file_id"));
        assertFalse(readProps.containsKey("filePath"));

        Map<String, Object> writeSchema = JSON.readValue(byName.get("write").getToolDefinition().inputSchema(), Map.class);
        assertTrue(((Map<String, Object>) writeSchema.get("properties")).containsKey("path"));
        assertFalse(((Map<String, Object>) writeSchema.get("properties")).containsKey("filePath"));

        Map<String, Object> editSchema = JSON.readValue(byName.get("edit").getToolDefinition().inputSchema(), Map.class);
        Map<String, Object> editProps = (Map<String, Object>) editSchema.get("properties");
        assertTrue(editProps.keySet().containsAll(List.of("path", "old_string", "new_string", "replace_all")));

        Map<String, Object> shellSchema = JSON.readValue(byName.get("shell").getToolDefinition().inputSchema(), Map.class);
        assertEquals(List.of("command"), shellSchema.get("required"));
    }

    private static void assertPairedLastRound(Prompt prompt) {
        List<Message> instructions = prompt.getInstructions();
        int assistantIndex = -1;
        for (int i = instructions.size() - 1; i >= 0; i--) {
            if (instructions.get(i) instanceof AssistantMessage a && a.hasToolCalls()) {
                assistantIndex = i;
                break;
            }
        }
        assertTrue(assistantIndex >= 0, "应找到带工具调用的 assistant 消息");
        AssistantMessage assistant = (AssistantMessage) instructions.get(assistantIndex);
        int toolIndex = -1;
        for (int i = assistantIndex + 1; i < instructions.size(); i++) {
            if (instructions.get(i) instanceof ToolResponseMessage) {
                toolIndex = i;
                break;
            }
        }
        assertTrue(toolIndex > assistantIndex, "assistant 工具调用后必须紧跟 ToolResponseMessage（无孤儿 tool_call）");
        ToolResponseMessage responses = (ToolResponseMessage) instructions.get(toolIndex);
        assertEquals(assistant.getToolCalls().size(), responses.getResponses().size());
        for (int i = 0; i < assistant.getToolCalls().size(); i++) {
            assertEquals(assistant.getToolCalls().get(i).id(), responses.getResponses().get(i).id());
        }
    }

    private static List<ToolResponseMessage.ToolResponse> lastToolResponses(Prompt prompt) {
        for (int i = prompt.getInstructions().size() - 1; i >= 0; i--) {
            if (prompt.getInstructions().get(i) instanceof ToolResponseMessage trm) {
                return trm.getResponses();
            }
        }
        throw new AssertionError("prompt 中未找到 ToolResponseMessage");
    }

    private SessionManager agent(ChatModel model, ToolCallingManager manager,
                                 List<ToolCallbackProvider> providers) {
        return TestSessionManagers.create(model, sessions, repository, turns, manager, providers);
    }

    private static ToolCallbackProvider providerOf(Object... beans) {
        return ToolCallbackProvider.from(ToolCallbacks.from(beans));
    }

    private static ChatResponse text(String value) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(value))));
    }

    private static ChatResponse toolResponse(List<AssistantMessage.ToolCall> calls) {
        return new ChatResponse(List.of(new Generation(
            AssistantMessage.builder().content("").toolCalls(calls).build())));
    }

    private static List<AssistantMessage.ToolCall> calls(AssistantMessage.ToolCall... items) {
        return new ArrayList<>(Arrays.asList(items));
    }

    @SuppressWarnings("unchecked")
    private static JpaRepository<cn.procsl.ping.boot.ai.domain.MediaFile, String> mockFileRepo() {
        JpaRepository<cn.procsl.ping.boot.ai.domain.MediaFile, String> repo = org.mockito.Mockito.mock(JpaRepository.class);
        Map<String, cn.procsl.ping.boot.ai.domain.MediaFile> store = new HashMap<>();
        org.mockito.Mockito.when(repo.save(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            cn.procsl.ping.boot.ai.domain.MediaFile f = inv.getArgument(0);
            store.put(f.getId(), f);
            return f;
        });
        org.mockito.Mockito.when(repo.findById(org.mockito.ArgumentMatchers.anyString()))
            .thenAnswer(inv -> java.util.Optional.ofNullable(store.get(inv.getArgument(0))));
        org.mockito.Mockito.when(repo.findAllById(org.mockito.ArgumentMatchers.any())).thenAnswer(inv -> {
            List<cn.procsl.ping.boot.ai.domain.MediaFile> out = new ArrayList<>();
            for (Object id : (Iterable<?>) inv.getArgument(0)) {
                if (store.containsKey(id.toString())) out.add(store.get(id.toString()));
            }
            return out;
        });
        return repo;
    }

    public static class CountTool {
        final AtomicInteger count = new AtomicInteger();
        @Tool(name = "countTool", description = "计数测试工具", requiresConfirmation = true)
        public String countTool() {
            count.incrementAndGet();
            return "ok-" + count.get();
        }
    }

    public static class ConfirmTool {
        final AtomicInteger count = new AtomicInteger();
        @Tool(name = "confirmTool", description = "确认测试工具", requiresConfirmation = true)
        public String confirmTool() {
            count.incrementAndGet();
            return "confirm-" + count.get();
        }
    }

    public static class OtherTool {
        final AtomicInteger count = new AtomicInteger();
        @Tool(name = "otherTool", description = "另一确认工具", requiresConfirmation = true)
        public String otherTool() {
            count.incrementAndGet();
            return "other-" + count.get();
        }
    }

    public static class StrictTool {
        @Tool(name = "strictTool", description = "含 primitive 参数的工具", requiresConfirmation = true)
        public String strictTool(@ToolParam(description = "文本") String s,
                                 @ToolParam(description = "数字", required = false) int n) {
            return s + ":" + n;
        }
    }

    public static class SecretTool {
        @Tool(name = "secretTool", description = "未挂载的全局敏感工具", requiresConfirmation = true)
        public String secretTool() {
            return "SECRET_LEAKED";
        }
    }

    private static final class ScriptedModel implements ChatModel {
        private final List<Prompt> prompts;
        private final Deque<FluxHolder> streams = new ArrayDeque<>();

        ScriptedModel(List<Prompt> prompts) {
            this.prompts = prompts;
        }

        void then(ChatResponse response) {
            streams.add(new FluxHolder(List.of(response)));
        }

        @Override
        public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            prompts.add(prompt);
            return streams.poll().responses().get(0);
        }

        @Override
        public reactor.core.publisher.Flux<ChatResponse> stream(Prompt prompt) {
            prompts.add(prompt);
            FluxHolder next = streams.poll();
            if (next == null) {
                throw new IllegalStateException("没有预置的模型响应");
            }
            return reactor.core.publisher.Flux.fromIterable(next.responses());
        }
    }

    private record FluxHolder(List<ChatResponse> responses) { }
}
