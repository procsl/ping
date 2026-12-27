package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;

import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;

import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.run.AgentRunService;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.tool.ToolCallingManagerProvider;
import cn.procsl.ping.boot.ai.common.ToolErrors;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import cn.procsl.ping.boot.ai.common.ServiceException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingProperties;
import io.micrometer.observation.ObservationRegistry;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.ai.tool.observation.ToolCallingObservationConvention;
import org.springframework.ai.tool.resolution.ToolCallbackResolver;
import org.springframework.beans.factory.ObjectProvider;
import reactor.core.publisher.Flux;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@DisplayName("非交互运行编排核心")
class AgentRunServiceTest {

    private TestRig rig;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        rig = new TestRig();
    }

    @Test
    @DisplayName("普通文本回合完成并产出 run.started -> llm.* -> run.finished")
    void simpleTextCompletes() {
        rig.model.thenFlux(Flux.just(text("你好"), text("世界")));
        List<StreamEvent> events = new ArrayList<>();

        AgentRunService.RunResult result = rig.runService.runBlocking(
            command("hi").build(), events::add);

        assertEquals(AgentRunService.STATUS_COMPLETED, result.status());
        assertEquals(0, result.exitCode());
        assertEquals("你好世界", result.text());
        assertTrue(result.created());
        assertNull(result.forkedFrom());
        assertNotNull(result.sessionId());
        assertEquals(AgentRunService.EVENT_STARTED, events.get(0).type());
        assertEquals(AgentRunService.EVENT_FINISHED, events.get(events.size() - 1).type());
        assertEquals("completed", events.get(events.size() - 1).payload().get("status"));
        assertEquals(2, rig.sessions.getActiveMessages(result.sessionId()).size());
    }

    @Test
    @DisplayName("未开 auto 时 ASK 自动拒绝、会话恢复空闲且退出码为 1")
    void askWithoutAutoIsDeniedAndSessionUnblocked() {
        rig.model.then(toolCall("c1", "danger", "{\"arg\":\"x\"}"));
        rig.model.then(text("被拒绝后的最终回答"));

        List<StreamEvent> events = new ArrayList<>();
        AgentRunService.RunResult result = rig.runService.runBlocking(
            command("执行危险操作").auto(false).build(), events::add);

        assertEquals(AgentRunService.STATUS_APPROVAL_DENIED, result.status());
        assertEquals(1, result.exitCode());
        assertEquals(List.of(), rig.tool.seen, "未批准工具不能执行");
        assertEquals("被拒绝后的最终回答", result.text());
        assertFalse(rig.turns.status(result.sessionId()).isRunning());
        assertFalse(rig.turns.status(result.sessionId()).isParked(), "会话不得停留在 parked 状态");
        assertTrue(hasType(events, "llm.approval_required"));
        assertTrue(modelSawToolResponse(rig.model.prompts.get(1), "auto"));
    }

    @Test
    @DisplayName("--auto 自动批准非 deny 的 ASK 调用并恢复执行")
    void askWithAutoApprovesAndExecutes() {
        rig.model.then(toolCall("c1", "danger", "{\"arg\":\"x\"}"));
        rig.model.then(text("执行完成"));

        AgentRunService.RunResult result = rig.runService.runBlocking(
            command("执行").auto(true).build(), null);

        assertEquals(AgentRunService.STATUS_COMPLETED, result.status());
        assertEquals(0, result.exitCode());
        assertEquals(List.of("x"), rig.tool.seen);
        assertEquals("执行完成", result.text());
        assertTrue(modelSawToolResponse(rig.model.prompts.get(1), "ok:x"));
    }

    @Test
    @DisplayName("硬 DENY 规则在执行前直接拦截，--auto 也不绕过且不进入审批暂停")
    void denyRuleBlocksInlineEvenWithAuto() {
        rig.model.then(toolCall("c1", "danger", "{\"arg\":\"y\"}"));
        rig.model.then(text("按规则拒绝后结束"));

        List<StreamEvent> events = new ArrayList<>();
        AgentRunService.RunCommand cmd = command("执行")
            .auto(true)
            .permissions(List.of(PermissionRule.of("danger", "*", "deny")))
            .build();
        AgentRunService.RunResult result = rig.runService.runBlocking(cmd, events::add);

        assertEquals(List.of(), rig.tool.seen);
        assertFalse(hasType(events, "llm.approval_required"), "deny 不进入审批事件");
        assertTrue(hasType(events, "llm.tool_result"));
        assertEquals(AgentRunService.STATUS_COMPLETED, result.status());
        assertEquals("按规则拒绝后结束", result.text());
    }

    @Test
    @DisplayName("session / continue / fork / archived 会话解析与规则叠加")
    void sessionSelectionContinueForkArchived() {
        rig.model.then(text("第一轮")).then(text("继续")).then(text("归档继续")).then(text("分叉"));
        var base = rig.sessionManager.create(SessionManager.CreateCommand.of("base"));
        rig.sessionManager.send(base.id(), SessionManager.SendCommand.direct("第一轮")).blockLast();
        var archived = rig.sessionManager.create(new SessionManager.CreateCommand(
            "arch", null, null, null, null, null, null, null, null, true));
        assertEquals(base.id(), rig.sessionManager.latest(false).orElseThrow().id());
        assertEquals(archived.id(), rig.sessionManager.latest(true).orElseThrow().id());

        AgentRunService.RunResult cont = rig.runService.runBlocking(
            command("接着做").continueSession(true).build(), null);
        assertEquals(base.id(), cont.sessionId());
        assertFalse(cont.created());
        assertEquals("继续", cont.text());

        AgentRunService.RunResult contArch = rig.runService.runBlocking(
            command("归档里接着").continueSession(true).archived(true).build(), null);
        assertEquals(archived.id(), contArch.sessionId());

        int baseMessagesBefore = rig.sessions.getActiveMessages(base.id()).size();
        AgentRunService.RunResult forked = rig.runService.runBlocking(
            command("从 base 分叉").sessionId(base.id()).fork(true)
                .permissions(List.of(PermissionRule.of("danger", "*", "allow"))).build(), null);
        assertTrue(forked.created());
        assertEquals(base.id(), forked.forkedFrom());
        assertNotEquals(base.id(), forked.sessionId());
        assertTrue(rig.sessions.getActiveMessages(forked.sessionId()).size() > baseMessagesBefore);
        assertEquals(0, PermissionRule.parseRulesValue(rig.runtimeSettings.sessionOverrides(forked.sessionId()).get(RuntimeSettingsResolver.PERMISSIONS_RULES)).size(),
            "单次运行传入的权限规则不应持久化到分叉会话配置");

        rig.model.then(text("已有会话加规则"));
        rig.runService.runBlocking(command("再来").sessionId(base.id())
            .permissions(List.of(PermissionRule.of("danger", "*", "allow"))).build(), null);
        assertEquals(0, PermissionRule.parseRulesValue(rig.runtimeSettings.sessionOverrides(base.id()).get(RuntimeSettingsResolver.PERMISSIONS_RULES)).size(),
            "已有会话上运行级权限规则不应写进持久化设置");

        assertThrows(ServiceException.class, () -> rig.runService.runBlocking(
            command("x").sessionId(base.id()).continueSession(true).build(), null));
        assertThrows(ServiceException.class, () -> rig.runService.runBlocking(
            command("x").fork(true).build(), null));
        assertThrows(ServiceException.class, () -> rig.runService.runBlocking(
            new AgentRunService.RunCommand(null, null, null, "  ", null, null,
                null, null, null, null, null, null, null), null));

        AgentRunService.RunCommand missing = command("x").sessionId("not-exist").build();
        ServiceException notFound = assertThrows(ServiceException.class,
            () -> rig.runService.runStream(missing));
        assertEquals(404, notFound.getStatusCode(), "runStream 必须在订阅前同步抛 404");
    }

    @Test
    @DisplayName("模型异常事件流返回 failed 状态与错误详情")
    void modelErrorFluxProducesFailedResult() {
        rig.model.thenFlux(Flux.error(new RuntimeException("模型服务连接失败")));

        List<StreamEvent> events = new ArrayList<>();
        AgentRunService.RunResult result = rig.runService.runBlocking(
            command("hi").build(), events::add);

        assertEquals(AgentRunService.STATUS_FAILED, result.status());
        assertEquals(1, result.exitCode());
        assertNotNull(result.errorMessage());
        assertTrue(result.errorMessage().contains("模型服务连接失败"));
        assertTrue(hasType(events, "llm.error"));
        assertEquals(AgentRunService.EVENT_FINISHED, events.get(events.size() - 1).type());
    }

    @Test
    @DisplayName("边缘分支：取消空流、同步错误信号、空审批与审批死循环保护")
    @SuppressWarnings("unchecked")
    void edgeBranchesWithMockedSessionManager() {
        SessionManager mockSessions = mock(SessionManager.class);
        ToolSettingService tools = mock(ToolSettingService.class);
        SessionManager.SessionView view = new SessionManager.SessionView("s1", "s1", null, null, null, null,
            Map.of(), false, null, null, "IDLE", null, null);
        when(mockSessions.get(eq("s1"), any())).thenReturn(view);
        when(mockSessions.update(eq("s1"), any())).thenReturn(view);
        when(tools.policyForSession(eq("s1"), any())).thenReturn(ToolPermissionPolicy.fromConfirmations(Map.of()));

        AgentRunService service = new AgentRunService(mockSessions, tools, Duration.ofSeconds(5));
        when(mockSessions.send(eq("s1"), any())).thenReturn(Flux.empty());
        AgentRunService.RunResult cancelled = service.runBlocking(
            command("hi").sessionId("s1").build(), null);
        assertEquals(AgentRunService.STATUS_CANCELLED, cancelled.status());
        assertEquals(1, cancelled.exitCode());

        reset(mockSessions);
        when(mockSessions.get(eq("s1"), any())).thenReturn(view);
        when(mockSessions.update(eq("s1"), any())).thenReturn(view);
        when(mockSessions.send(eq("s1"), any()))
            .thenReturn(Flux.error(new ServiceException(409, "AGENT_BUSY", "会话忙")));
        List<StreamEvent> emitted = new ArrayList<>();
        AgentRunService.RunResult busy = service.runBlocking(
            command("hi").sessionId("s1").build(), emitted::add);
        assertEquals(AgentRunService.STATUS_FAILED, busy.status());
        assertEquals("AGENT_BUSY", busy.errorCode());
        assertTrue(emitted.stream().anyMatch(e -> e.type().equals("llm.error")
            && "AGENT_BUSY".equals(e.payload().get("code"))));

        Map<String, Object> nonAwaiting = Map.of(
            "key", "c1", "name", "danger", "arguments", "{}", "awaiting_decision", false);
        StreamEvent emptyApproval = StreamEvent.of("llm.approval_required", Map.of(
            "question_id", "q0", "tool_calls", List.of(nonAwaiting)));
        reset(mockSessions);
        when(mockSessions.get(eq("s1"), any())).thenReturn(view);
        when(mockSessions.update(eq("s1"), any())).thenReturn(view);
        when(mockSessions.send(eq("s1"), any())).thenReturn(Flux.just(emptyApproval));
        AgentRunService.RunResult emptyRes = service.runBlocking(
            command("hi").sessionId("s1").build(), null);
        assertEquals("APPROVAL_EMPTY", emptyRes.errorCode());

        Map<String, Object> awaiting = Map.of(
            "key", "c1", "name", "danger", "arguments", "{}", "awaiting_decision", true);
        StreamEvent approval = StreamEvent.of("llm.approval_required", Map.of(
            "question_id", "q1", "tool_calls", List.of(awaiting)));
        reset(mockSessions);
        when(mockSessions.get(eq("s1"), any())).thenReturn(view);
        when(mockSessions.update(eq("s1"), any())).thenReturn(view);
        when(mockSessions.send(eq("s1"), any())).thenReturn(Flux.just(approval));
        AgentRunService.RunResult loop = service.runBlocking(
            command("hi").sessionId("s1").build(), null);
        assertEquals("APPROVAL_LOOP_LIMIT", loop.errorCode());
        assertEquals(AgentRunService.STATUS_FAILED, loop.status());
    }

    @Test
    @DisplayName("runStream 以 NDJSON 事件序列完整结束并在取消时触发取消逻辑")
    void runStreamFluxCompletesAndCancellationCancelsSession() {
        rig.model.thenFlux(Flux.just(text("流式答案")));
        List<StreamEvent> events = rig.runService.runStream(command("hi").build())
            .collectList().block(Duration.ofSeconds(10));
        assertNotNull(events);
        assertEquals(AgentRunService.EVENT_STARTED, events.get(0).type());
        assertEquals(AgentRunService.EVENT_FINISHED, events.get(events.size() - 1).type());

        SessionManager mockSessions = mock(SessionManager.class);
        ToolSettingService tools = mock(ToolSettingService.class);
        SessionManager.SessionView view = new SessionManager.SessionView("s1", "s1", null, null, null, null,
            Map.of(), false, null, null, "IDLE", null, null);
        when(mockSessions.get(eq("s1"), any())).thenReturn(view);
        when(mockSessions.update(eq("s1"), any())).thenReturn(view);
        reactor.core.publisher.Sinks.Many<StreamEvent> turnSink =
            reactor.core.publisher.Sinks.many().multicast().onBackpressureBuffer();
        when(mockSessions.send(eq("s1"), any())).thenReturn(turnSink.asFlux());
        AgentRunService cancellable = new AgentRunService(mockSessions, tools);
        var disposable = cancellable.runStream(
            command("hi").sessionId("s1").build()).subscribe();
        disposable.dispose();
        turnSink.tryEmitComplete();
        verify(mockSessions, timeout(2000)).update(eq("s1"), any());
    }

    private static boolean modelSawToolResponse(Prompt prompt, String expectedPart) {
        for (Message m : prompt.getInstructions()) {
            if (m instanceof ToolResponseMessage trm) {
                for (var r : trm.getResponses()) {
                    if (r.responseData() != null && r.responseData().contains(expectedPart)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static boolean hasType(List<StreamEvent> events, String type) {
        return events.stream().anyMatch(e -> type.equals(e.type()));
    }

    private static ChatResponse text(String value) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(value))));
    }

    private static ChatResponse toolCall(String id, String name, String args) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder()
            .content("").toolCalls(List.of(
                new AssistantMessage.ToolCall(id, "function", name, args))).build())));
    }

    private static CommandBuilder command(String text) {
        return new CommandBuilder(text);
    }

    private static final class CommandBuilder {
        private final AgentRunService.RunCommand seed;
        private String sessionId;
        private Boolean cont;
        private Boolean fork;
        private Boolean archived;
        private Boolean auto;
        private List<PermissionRule> permissions;

        CommandBuilder(String text) {
            seed = new AgentRunService.RunCommand(null, null, null, text, null, null,
                null, null, null, null, null, null, null);
        }

        CommandBuilder sessionId(String v) { sessionId = v; return this; }
        CommandBuilder continueSession(boolean v) { cont = v; return this; }
        CommandBuilder fork(boolean v) { fork = v; return this; }
        CommandBuilder archived(boolean v) { archived = v; return this; }
        CommandBuilder auto(boolean v) { auto = v; return this; }
        CommandBuilder permissions(List<PermissionRule> v) { permissions = v; return this; }

        AgentRunService.RunCommand build() {
            return new AgentRunService.RunCommand(sessionId, cont, fork, seed.text(),
                null, null, null, null, null, "测试会话", archived, auto, permissions);
        }
    }

    static final class DangerTool {
        final List<String> seen = new ArrayList<>();

        @Tool(name = "danger", description = "危险操作", requiresConfirmation = true)
        public String danger(@ToolParam(description = "参数") String arg) {
            seen.add(arg);
            return "ok:" + arg;
        }
    }

    static final class ScriptedChatModel implements ChatModel {
        final Deque<Flux<ChatResponse>> streams = new ArrayDeque<>();
        final List<Prompt> prompts = new ArrayList<>();

        ScriptedChatModel then(ChatResponse... responses) {
            streams.add(Flux.just(responses));
            return this;
        }

        ScriptedChatModel thenFlux(Flux<ChatResponse> flux) {
            streams.add(flux);
            return this;
        }

        @Override
        public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException("仅支持流式");
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            prompts.add(prompt);
            Flux<ChatResponse> next = streams.poll();
            return next == null ? Flux.error(new IllegalStateException("没有预置模型响应")) : next;
        }
    }

    private static final class TestRig {
        final SessionRepository repository = InMemorySessionRepository.builder().build();
        final SessionService sessions = DefaultSessionService.builder()
            .sessionRepository(repository).build();
        final TurnService turns = new TurnService(sessions);
        final ScriptedChatModel model = new ScriptedChatModel();
        final DangerTool tool = new DangerTool();
        final SessionManager sessionManager;
        final ToolSettingService toolSettings;
        final RuntimeSettingsResolver runtimeSettings;
        final AgentRunService runService;

        @SuppressWarnings("unchecked")
        TestRig() {
            ToolRegistry registry = mock(ToolRegistry.class);
            when(registry.externalCallbacks()).thenReturn(List.of(ToolCallbacks.from(tool)));
            ObjectProvider<ObservationRegistry> obs = mock(ObjectProvider.class);
            when(obs.getIfUnique(any(Supplier.class))).thenAnswer(inv -> {
                Supplier<?> s = inv.getArgument(0);
                return s.get();
            });
            ObjectProvider<ToolCallingObservationConvention> conv = mock(ObjectProvider.class);
            ToolCallingManagerProvider provider = new ToolCallingManagerProvider(
                (ToolCallbackResolver) name -> null, ToolErrors::format,
                new ToolCallingProperties(), obs, conv);
            ChatClientFactory chatClients = new ChatClientFactory(
                model, null, sessions, registry, provider);
            toolSettings = mock(ToolSettingService.class);
            when(toolSettings.effectiveSessionConfirmations(anyString())).thenReturn(Map.of());
            when(toolSettings.sessionOverrides(anyString())).thenReturn(Map.of());
            java.util.Map<String, java.util.Map<String, Object>> sessionSettings = new java.util.HashMap<>();
            runtimeSettings = mock(RuntimeSettingsResolver.class);
            when(runtimeSettings.resolve(anyString())).thenAnswer(inv -> {
                String sid = inv.getArgument(0);
                java.util.Map<String, Object> overrides = sessionSettings.getOrDefault(sid, Map.of());
                return new RuntimeSnapshot(null, null, null, Map.of(),
                    PermissionRule.parseRulesValue(
                        overrides.get(RuntimeSettingsResolver.PERMISSIONS_RULES)));
            });
            when(runtimeSettings.resolve(anyString(), any())).thenAnswer(inv -> {
                String sid = inv.getArgument(0);
                java.util.Map<String, Object> overrides = sessionSettings.getOrDefault(sid, Map.of());
                return new RuntimeSnapshot(null, null, null, Map.of(),
                    PermissionRule.parseRulesValue(
                        overrides.get(RuntimeSettingsResolver.PERMISSIONS_RULES)));
            });
            when(runtimeSettings.resolveDefault()).thenReturn(
                new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
            when(runtimeSettings.sessionOverrides(anyString())).thenAnswer(inv ->
                sessionSettings.getOrDefault(inv.getArgument(0), Map.of()));
            when(runtimeSettings.globalOverrides()).thenReturn(Map.of());
            org.mockito.Mockito.doAnswer(inv -> {
                String sid = inv.getArgument(0);
                Map<String, Object> values = inv.getArgument(1);
                List<String> clear = inv.getArgument(2);
                Map<String, Object> current = new java.util.HashMap<>(
                    sessionSettings.getOrDefault(sid, Map.of()));
                current.putAll(values);
                clear.forEach(current::remove);
                sessionSettings.put(sid, current);
                return null;
            }).when(runtimeSettings).writeSession(anyString(), any(), any());
            when(toolSettings.policyFor(any(), any())).thenAnswer(inv -> {
                RuntimeSnapshot snap = inv.getArgument(0);
                List<PermissionRule> extra = inv.getArgument(1);
                List<PermissionRule> merged = new ArrayList<>(snap.permissionRules());
                if (extra != null) merged.addAll(extra);
                return new ToolPermissionPolicy(merged, Map.of());
            });
            when(toolSettings.policyForSession(anyString(), any())).thenAnswer(inv -> {
                String sid = inv.getArgument(0);
                List<PermissionRule> extra = inv.getArgument(1);
                List<PermissionRule> merged = new ArrayList<>(runtimeSettings.resolve(sid).permissionRules());
                if (extra != null) merged.addAll(extra);
                return new ToolPermissionPolicy(merged, Map.of());
            });
            sessionManager = TestSessionManagers.create(sessions, turns, chatClients, null,
                toolSettings, repository, null, null, null, runtimeSettings);
            runService = new AgentRunService(sessionManager, toolSettings, Duration.ofSeconds(20));
        }
    }
}
