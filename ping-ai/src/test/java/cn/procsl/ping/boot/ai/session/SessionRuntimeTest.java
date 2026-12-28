package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.session.command.Approval;
import cn.procsl.ping.boot.ai.session.command.Cancel;
import cn.procsl.ping.boot.ai.session.command.Configure;
import cn.procsl.ping.boot.ai.session.command.Delivery;
import cn.procsl.ping.boot.ai.session.command.Message;
import cn.procsl.ping.boot.ai.session.command.Command;
import cn.procsl.ping.boot.ai.session.command.SessionSpec;
import cn.procsl.ping.boot.ai.session.command.ToolDecision;
import cn.procsl.ping.boot.ai.session.output.Cursor;
import cn.procsl.ping.boot.ai.session.output.HistoryPage;
import cn.procsl.ping.boot.ai.session.output.PendingApproval;
import cn.procsl.ping.boot.ai.session.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.session.output.SessionState;
import cn.procsl.ping.boot.ai.session.output.StateProperty;
import cn.procsl.ping.boot.ai.session.output.SubmissionAck;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("SessionRuntime 会话内核单元测试")
class SessionRuntimeTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(12);

    private SessionRepository repository;
    private SessionService sessions;
    private TurnService turns;
    private RuntimeSettingsResolver settings;
    private AtomicReference<RuntimeSnapshot> runtimeSnapshot;
    private Map<String, Map<String, Object>> sessionOverrides;
    private ScriptedChatModel model;
    private SessionRuntime currentRuntime;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        repository = InMemorySessionRepository.builder().build();
        sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        turns = new TurnService(sessions);
        runtimeSnapshot = new AtomicReference<>(new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        sessionOverrides = new ConcurrentHashMap<>();
        settings = mock(RuntimeSettingsResolver.class);
        when(settings.resolve(anyString())).thenAnswer(inv -> {
            Map<String, Object> values = sessionOverrides.getOrDefault(inv.getArgument(0), Map.of());
            RuntimeSnapshot base = runtimeSnapshot.get();
            Long agentId = values.get(RuntimeSettingsResolver.AGENT_DEFAULT_ID) instanceof Number n
                ? n.longValue() : base.agentId();
            return new RuntimeSnapshot(agentId, base.modelRef(), base.reasoningEffort(),
                base.toolConfirmations(), base.permissionRules());
        });
        when(settings.sessionOverrides(anyString())).thenAnswer(inv ->
            sessionOverrides.getOrDefault(inv.getArgument(0), Map.of()));
        doAnswer(inv -> {
            String id = inv.getArgument(0);
            Map<String, Object> values = new ConcurrentHashMap<>(sessionOverrides.getOrDefault(id, Map.of()));
            Map<String, Object> patch = inv.getArgument(1);
            List<String> clear = inv.getArgument(2);
            if (patch != null) values.putAll(patch);
            if (clear != null) clear.forEach(values::remove);
            sessionOverrides.put(id, values);
            return null;
        }).when(settings).writeSession(anyString(), any(), any());
        doAnswer(inv -> {
            sessionOverrides.remove(inv.getArgument(0));
            return null;
        }).when(settings).clearSession(anyString());

        model = new ScriptedChatModel();
    }

    private SessionRuntime runtime(List<ToolCallback> tools) {
        currentRuntime = new SessionRuntime(sessions, repository, turns, model, settings, tools, null);
        return currentRuntime;
    }

    @Test
    @DisplayName("create 支持全新与分支来源，fork 不继承源会话回合状态")
    void createSupportsForkOrigin() {
        runtimeSnapshot.set(new RuntimeSnapshot(null, null, "high", Map.of(), List.of()));
        SessionRuntime runtime = runtime(List.of());
        model.thenText("第一答").thenText("第二答");

        SessionSnapshot created = runtime.create(SessionSpec.of("源会话"));
        String turn1 = runtime.submit(created.sessionId(), Command.message(Message.of("问题一"))).turnId();
        awaitTurn(created.sessionId(), turn1, "END_TURN");
        String turn2 = runtime.submit(created.sessionId(), Command.message(Message.of("问题二"))).turnId();
        awaitTurn(created.sessionId(), turn2, "END_TURN");

        SessionSpec forkSpec = SessionSpec.builder()
            .origin(SessionSpec.Origin.prefix(created.sessionId(), 0))
            .title("分支会话")
            .build();
        SessionSnapshot branch = runtime.create(forkSpec);
        assertNotEquals(created.sessionId(), branch.sessionId());
        assertEquals(SessionState.IDLE, branch.state().type());
        assertEquals("high", branch.config().reasoningEffort());

        List<String> branchUsers = messageTexts(branch.sessionId(), TimelineEvent.USER_MESSAGE);
        assertEquals(List.of("问题一"), branchUsers);
        assertEquals(List.of("第一答"), messageTexts(branch.sessionId(), TimelineEvent.ASSISTANT_MESSAGE));
        assertEquals("第一答", lastMessageText(branch.sessionId(), TimelineEvent.ASSISTANT_MESSAGE));
    }

    @Test
    @DisplayName("源会话运行中也可基于历史消息创建分支，只复制 MESSAGE 消息且不继承回合状态")
    void forkFromRunningSourceCopiesOnlyMessages() throws Exception {
        SessionRuntime runtime = runtime(List.of());
        model.thenText("第一答").thenFlux(Flux.concat(Flux.just(text("进行中的片段")), Flux.never()));
        SessionSnapshot source = runtime.create(SessionSpec.builder().title("源会话").build());
        String firstTurn = runtime.submit(source.sessionId(), Command.message(Message.of("第一问"))).turnId();
        awaitTurn(source.sessionId(), firstTurn, "END_TURN");

        String runningTurn = runtime.submit(source.sessionId(), Command.message(Message.of("进行中的第二问"))).turnId();
        awaitCondition(() -> turns.status(source.sessionId()).isRunning(), TIMEOUT);
        awaitCondition(() -> sessions.getEvents(source.sessionId(),
            org.springframework.ai.session.EventFilter.builder()
                .eventTypes(Set.of(org.springframework.ai.session.EventType.MESSAGE)).build()).size() >= 3, TIMEOUT);

        SessionSnapshot branch = runtime.create(SessionSpec.builder()
            .origin(SessionSpec.Origin.latest(source.sessionId())).build());

        assertNotEquals(source.sessionId(), branch.sessionId());
        assertEquals(SessionState.IDLE, branch.state().type());
        assertFalse(turns.status(branch.sessionId()).isRunning());
        assertEquals("源会话 · 分支", branch.metadata().title());
        assertEquals(List.of("第一问", "进行中的第二问"), messageTexts(branch.sessionId(), TimelineEvent.USER_MESSAGE));
        assertEquals(List.of("第一答"), messageTexts(branch.sessionId(), TimelineEvent.ASSISTANT_MESSAGE));
        assertTrue(sessions.getEvents(branch.sessionId(), org.springframework.ai.session.EventFilter.all())
            .stream().allMatch(event -> org.springframework.ai.session.EventType.MESSAGE.equals(event.getType())));

        runtime.submit(source.sessionId(), Command.cancel(new Cancel("清理")));
        awaitTurn(source.sessionId(), runningTurn, "STOPPED");
    }

    @Test
    @DisplayName("非法分支位置在创建会话前抛错，不留下孤儿会话")
    void invalidOriginLeavesNoOrphanSession() {
        SessionRuntime runtime = runtime(List.of());
        SessionSnapshot source = runtime.create(SessionSpec.of("源会话"));
        int before = repository.findByMetadata("agent", "true").size();

        SessionRuntimeException error = assertThrows(SessionRuntimeException.class, () ->
            runtime.create(SessionSpec.builder()
                .origin(SessionSpec.Origin.prefix(source.sessionId(), 99)).build()));
        assertEquals("MESSAGE_NOT_FOUND", error.code());
        assertEquals(before, repository.findByMetadata("agent", "true").size(), "失败时不应产生新的会话记录");
    }

    @Test
    @DisplayName("正常对话走官方 TurnService/SessionService 落盘并发出流式事件")
    void normalConversationUsesOfficialFramework() {
        runtimeSnapshot.set(new RuntimeSnapshot(null, null, "high", Map.of(), List.of()));
        SessionRuntime runtime = runtime(List.of());
        model.thenText("你", "好");
        SessionSnapshot session = runtime.create(SessionSpec.of("聊天"));

        SubmissionAck ack = runtime.submit(session.sessionId(), Command.message(Message.of("在吗")));
        assertEquals(SubmissionAck.STARTED, ack.type());
        TimelineEvent.StatusBody terminal = awaitTurn(session.sessionId(), ack.turnId(), "END_TURN");
        assertEquals("END_TURN", terminal.stopReason());

        assertEquals(StopReason.END_TURN, turns.status(session.sessionId()).stopReason());
        assertEquals(List.of("在吗", "你好"), sessions.getActiveMessages(session.sessionId())
            .stream().map(m -> m.getText()).toList());

        HistoryPage page = runtime.history(session.sessionId(), Cursor.forward(null), 50);
        assertTrue(page.items().stream().anyMatch(item -> TimelineEvent.USER_MESSAGE.equals(item.type())));
        assertTrue(page.items().stream().anyMatch(item -> TimelineEvent.ASSISTANT_MESSAGE.equals(item.type())));
        assertTrue(page.items().stream().anyMatch(item -> TimelineEvent.STATUS.equals(item.type())));
    }

    @Test
    @DisplayName("stream 输出实时片段；外部取消订阅不会取消内部回合")
    void disconnectingStreamSubscriberDoesNotCancelTurn() throws Exception {
        SessionRuntime runtime = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("前半")), Mono.delay(Duration.ofMillis(300)).thenMany(Flux.just(text("后半")))));
        SessionSnapshot session = runtime.create(SessionSpec.of("断线测试"));

        CountDownLatch gotFirst = new CountDownLatch(1);
        AtomicReference<TimelineEvent<?>> first = new AtomicReference<>();
        var disposable = runtime.stream(session.sessionId())
            .filter(event -> TimelineEvent.TEXT_DELTA.equals(event.type()))
            .subscribeOn(Schedulers.boundedElastic())
            .subscribe(event -> { first.compareAndSet(null, event); gotFirst.countDown(); });

        SubmissionAck ack = runtime.submit(session.sessionId(), Command.message(Message.of("继续")));
        assertTrue(gotFirst.await(5, TimeUnit.SECONDS));
        assertEquals(TimelineEvent.TEXT_DELTA, first.get().type());
        disposable.dispose();
        awaitTurn(session.sessionId(), ack.turnId(), "END_TURN");

        assertEquals(SessionState.IDLE, runtime.snapshot(session.sessionId()).state().type());
        assertEquals("前半后半", sessions.getActiveMessages(session.sessionId()).stream()
            .filter(m -> m.getMessageType() == MessageType.ASSISTANT).reduce((a, b) -> b).orElseThrow().getText());
    }

    @Test
    @DisplayName("工具审批允许与拒绝都通过 submit 的 Approval 输入驱动")
    void approvalApproveAndRejectThroughSubmit() {
        DangerTool tool = new DangerTool();
        List<ToolCallback> tools = Arrays.asList(ToolCallbacks.from(tool));
        SessionRuntime runtime = runtime(tools);

        model.thenToolCall("call-1", "danger", "{\"value\":\"A\"}").thenText("允许后的回答");
        SessionSnapshot session = runtime.create(SessionSpec.of("审批允许"));
        String firstTurn = runtime.submit(session.sessionId(), Command.message(Message.of("执行危险操作"))).turnId();
        awaitTurn(session.sessionId(), firstTurn, "PARKED");

        SessionSnapshot parked = runtime.snapshot(session.sessionId());
        assertEquals(SessionState.PARKED, parked.state().type());
        PendingApproval approval = parked.state().get(SessionState.PENDING_APPROVAL).orElseThrow();
        assertEquals(1, approval.calls().size());
        assertEquals(0, tool.calls.get());

        String resumeTurn = runtime.submit(session.sessionId(),
            Command.approval(new Approval(approval.questionId(),
                List.of(ToolDecision.allow(approval.calls().get(0).key()))))).turnId();
        awaitTurn(session.sessionId(), resumeTurn, "END_TURN");
        assertEquals(1, tool.calls.get());
        assertEquals(SessionState.IDLE, runtime.snapshot(session.sessionId()).state().type());
        HistoryPage history = runtime.history(session.sessionId(), Cursor.forward(null), 100);
        assertTrue(history.items().stream().anyMatch(item -> TimelineEvent.APPROVAL_REQUESTED.equals(item.type())));
        assertTrue(history.items().stream().anyMatch(item -> TimelineEvent.APPROVAL_DECIDED.equals(item.type())));

        model.thenToolCall("call-2", "danger", "{\"value\":\"B\"}").thenText("拒绝后的回答");
        String secondTurn = runtime.submit(session.sessionId(), Command.message(Message.of("再次执行"))).turnId();
        awaitTurn(session.sessionId(), secondTurn, "PARKED");
        String questionId2 = runtime.snapshot(session.sessionId()).state()
            .get(SessionState.PENDING_APPROVAL).orElseThrow().questionId();

        String secondCallKey = runtime.snapshot(session.sessionId()).state()
            .get(SessionState.PENDING_APPROVAL).orElseThrow().calls().get(0).key();
        String rejectTurn = runtime.submit(session.sessionId(), Command.approval(
            new Approval(questionId2, List.of(ToolDecision.deny(secondCallKey, "禁止执行"))))).turnId();
        awaitTurn(session.sessionId(), rejectTurn, "END_TURN");
        assertEquals(1, tool.calls.get(), "被拒绝的工具不应执行");
    }

    @Test
    @DisplayName("权限 DENY 直接拦截，不挂起也不执行工具")
    void permissionDenyNeverExecutesTool() {
        DangerTool tool = new DangerTool();
        List<ToolCallback> tools = Arrays.asList(ToolCallbacks.from(tool));
        runtimeSnapshot.set(new RuntimeSnapshot(null, null, null, Map.of(),
            List.of(PermissionRule.of("danger", "*", "deny"))));
        SessionRuntime runtime = runtime(tools);
        model.thenToolCall("call-d", "danger", "{\"value\":\"X\"}").thenText("被策略拦截后继续回答");

        SessionSnapshot session = runtime.create(SessionSpec.of("deny"));
        String turnId = runtime.submit(session.sessionId(), Command.message(Message.of("试试"))).turnId();
        assertEquals("END_TURN", awaitTurn(session.sessionId(), turnId, "END_TURN").stopReason());
        assertEquals(0, tool.calls.get());
        assertEquals(SessionState.IDLE, runtime.snapshot(session.sessionId()).state().type());
    }

    @Test
    @DisplayName("取消作为 Cancel 输入经 submit 提交，驱动官方 TurnService.stop")
    void cancelThroughSubmit() {
        SessionRuntime runtime = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("先输出一点")), Flux.never()));
        SessionSnapshot session = runtime.create(SessionSpec.of("取消测试"));

        SubmissionAck ack = runtime.submit(session.sessionId(), Command.message(Message.of("长任务")));
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);
        SubmissionAck cancelled = runtime.submit(session.sessionId(), Command.cancel(new Cancel("不跑了")));
        assertEquals(SubmissionAck.APPLIED, cancelled.type());

        awaitTurn(session.sessionId(), ack.turnId(), "STOPPED");
        SessionSnapshot snap = runtime.snapshot(session.sessionId());
        assertEquals(SessionState.IDLE, snap.state().type());
        assertEquals("STOPPED", snap.state().get(SessionState.STOP_REASON).orElseThrow());
    }

    @Test
    @DisplayName("取消的半截回复写入自定义 PARTIAL 事件而非模型消息日志，历史投影标记 interrupted")
    void cancelPersistsPartialAsCustomEventOutsideModelMessages() throws Exception {
        SessionRuntime runtime = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("前半段"), text("后半段")), Flux.never()));
        SessionSnapshot session = runtime.create(SessionSpec.of("半截回复测试"));

        AtomicInteger deltas = new AtomicInteger();
        var disposable = runtime.stream(session.sessionId())
            .filter(event -> TimelineEvent.TEXT_DELTA.equals(event.type()))
            .subscribe(event -> deltas.incrementAndGet());
        try {
            SubmissionAck ack = runtime.submit(session.sessionId(), Command.message(Message.of("长任务")));
            awaitCondition(() -> deltas.get() >= 2, TIMEOUT);
            runtime.submit(session.sessionId(), Command.cancel(new Cancel("停止")));
            awaitTurn(session.sessionId(), ack.turnId(), "STOPPED");
        } finally {
            disposable.dispose();
        }

        awaitCondition(() -> sessions.getEvents(session.sessionId(),
            org.springframework.ai.session.EventFilter.builder()
                .eventTypes(Set.of(cn.procsl.ping.boot.ai.session.internal.store.SessionStore.PARTIAL_TYPE)).build()).size() == 1,
            TIMEOUT);

        List<TimelineEvent.MessageBody> partialViews = runtime.history(session.sessionId(), null, 100).items().stream()
            .filter(item -> TimelineEvent.ASSISTANT_MESSAGE.equals(item.type()))
            .map(item -> (TimelineEvent.MessageBody) item.body())
            .filter(TimelineEvent.MessageBody::interrupted).toList();
        assertEquals(1, partialViews.size(), "历史中应有一条标记 interrupted 的半截回复");
        assertEquals("前半段后半段", partialViews.get(0).text());

        List<org.springframework.ai.session.SessionEvent> modelMessages = sessions.getEvents(session.sessionId(),
            org.springframework.ai.session.EventFilter.builder()
                .eventTypes(Set.of(org.springframework.ai.session.EventType.MESSAGE)).build());
        assertTrue(modelMessages.stream().noneMatch(event -> event.getMessage() instanceof AssistantMessage),
            "半截回复不得写入模型消费的 MESSAGE 事件");
        assertTrue(modelMessages.stream().allMatch(event ->
                !Boolean.TRUE.equals(event.getMetadata().get(SessionMetadata.INTERRUPTED))),
            "不再向消息 metadata 写入私有的 INTERRUPTED 标记");
    }

    @Test
    @DisplayName("正常完成的回合不写 PARTIAL 事件，完整回复不重复")
    void normalCompletionDoesNotWritePartialEvent() {
        SessionRuntime runtime = runtime(List.of());
        model.thenText("完整回答");
        SessionSnapshot session = runtime.create(SessionSpec.of("正常完成测试"));

        SubmissionAck ack = runtime.submit(session.sessionId(), Command.message(Message.of("你好")));
        awaitTurn(session.sessionId(), ack.turnId(), "END_TURN");

        assertTrue(sessions.getEvents(session.sessionId(),
            org.springframework.ai.session.EventFilter.builder()
                .eventTypes(Set.of(cn.procsl.ping.boot.ai.session.internal.store.SessionStore.PARTIAL_TYPE)).build()).isEmpty());
        assertEquals(List.of("完整回答"), messageTexts(session.sessionId(), TimelineEvent.ASSISTANT_MESSAGE));
    }

    @Test
    @DisplayName("运行中排队输入写入官方会话事件并在回合结束后自动续跑")
    void queueWhileBusyAndDrainAutomatically() {
        SessionRuntime runtime = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("第一答")), Mono.delay(Duration.ofMillis(350)).thenMany(Flux.just(text("尾")))))
            .thenText("第二答");
        SessionSnapshot session = runtime.create(SessionSpec.of("队列测试"));

        SubmissionAck first = runtime.submit(session.sessionId(), Command.message(Message.of("第一问")));
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);
        SubmissionAck second = runtime.submit(session.sessionId(), Command.message(
            Message.of("第二问").withDelivery(Delivery.QUEUE).withCommandId("client-msg-2")));
        assertEquals(SubmissionAck.ENQUEUED, second.type());

        SubmissionAck duplicate = runtime.submit(session.sessionId(), Command.message(
            Message.of("第二问").withDelivery(Delivery.QUEUE).withCommandId("client-msg-2")));
        assertEquals(second.queueItemId(), duplicate.queueItemId(), "相同 commandId 重试必须幂等");

        awaitTurn(session.sessionId(), first.turnId(), "END_TURN");
        awaitCondition(() -> runtime.snapshot(session.sessionId()).state()
            .get(SessionState.QUEUE).orElseThrow().items().isEmpty(), TIMEOUT);
        awaitCondition(() -> messageTexts(session.sessionId(), TimelineEvent.ASSISTANT_MESSAGE).contains("第二答"), TIMEOUT);
        assertEquals(List.of("第一问", "第二问"), messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE));
    }

    @Test
    @DisplayName("STEER 输入在运行中进入输入队列并注入后续模型步骤")
    void steerCommandIsConsumedInTurn() throws Exception {
        SteerBlockingTool tool = new SteerBlockingTool();
        List<ToolCallback> tools = Arrays.asList(ToolCallbacks.from(tool));
        SessionRuntime runtime = runtime(tools);
        model.thenToolCall("tool-s", "steady", "{}").thenText("已考虑补充条件");

        SessionSnapshot session = runtime.create(SessionSpec.of("steer"));
        String turnId = runtime.submit(session.sessionId(), Command.message(Message.of("开始任务"))).turnId();
        assertTrue(tool.started.await(5, TimeUnit.SECONDS));

        SubmissionAck steer = runtime.submit(session.sessionId(),
            Command.message(Message.of("补充条件：只看本地").withDelivery(Delivery.STEER)));
        assertEquals(SubmissionAck.ENQUEUED, steer.type());
        tool.release.countDown();
        awaitTurn(session.sessionId(), turnId, "END_TURN");

        awaitCondition(() -> messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE).contains("补充条件：只看本地"), TIMEOUT);
        assertEquals(1, tool.calls.get());
    }

    @Test
    @DisplayName("history 支持正向/反向游标与 limit，返回列表保持时间正序")
    void historySupportsForwardAndBackwardCursors() {
        SessionRuntime runtime = runtime(List.of());
        SessionSnapshot session = runtime.create(SessionSpec.of("游标测试"));
        for (int i = 1; i <= 6; i++) {
            sessions.appendMessage(session.sessionId(), new org.springframework.ai.chat.messages.UserMessage("m" + i));
        }

        HistoryPage lastTwo = runtime.history(session.sessionId(), Cursor.backward(null), 2);
        assertEquals(List.of("m5", "m6"), bodyTexts(lastTwo.items()));
        assertTrue(lastTwo.hasMore());

        HistoryPage olderTwo = runtime.history(session.sessionId(), Cursor.backward(lastTwo.firstCursor()), 2);
        assertEquals(List.of("m3", "m4"), bodyTexts(olderTwo.items()));
        assertTrue(olderTwo.hasMore());

        HistoryPage afterFirst = runtime.history(session.sessionId(), Cursor.forward("999999"), 2);
        assertTrue(afterFirst.items().isEmpty());
        assertFalse(afterFirst.hasMore());

        HistoryPage fromFirst = runtime.history(session.sessionId(), Cursor.forward(null), 1);
        HistoryPage nextTwo = runtime.history(session.sessionId(), Cursor.forward(fromFirst.lastCursor()), 2);
        assertEquals(List.of("m2", "m3"), bodyTexts(nextTwo.items()));
    }

    @Test
    @DisplayName("受理错误同步抛出且不写时间线；执行中失败进入 STATUS ERROR 与官方错误事件")
    void admissionErrorVersusExecutionFailure() {
        SessionRuntime runtime = runtime(List.of());
        SessionSnapshot session = runtime.create(SessionSpec.of("错误分层"));

        int before = runtime.history(session.sessionId(), Cursor.forward(null), 100).items().size();
        SessionRuntimeException rejected = assertThrows(SessionRuntimeException.class, () ->
            runtime.submit(session.sessionId(), Command.approval(new Approval("不存在的q", List.of()))));
        assertEquals("NOT_WAITING_APPROVAL", rejected.code());
        assertEquals(before, runtime.history(session.sessionId(), Cursor.forward(null), 100).items().size());

        model.thenFlux(Flux.concat(Flux.just(text("半截")), Flux.error(new IllegalStateException("上游断流"))));
        SubmissionAck ack = runtime.submit(session.sessionId(), Command.message(Message.of("会失败")));
        TimelineEvent.StatusBody failed = awaitTurn(session.sessionId(), ack.turnId(), "ERROR");
        assertEquals("ERROR", failed.stopReason());
        SessionSnapshot snap = runtime.snapshot(session.sessionId());
        assertEquals(SessionState.IDLE, snap.state().type());
        assertEquals(StopReason.ERROR, turns.status(session.sessionId()).stopReason());
        assertTrue(runtime.history(session.sessionId(), Cursor.forward(null), 100).items()
            .stream().anyMatch(item -> TimelineEvent.ERROR.equals(item.type())));
    }

    @Test
    @DisplayName("Configure 通过 submit 串行更新设置覆盖，忙碌时拒绝修改")
    void configureThroughSubmit() {
        SessionRuntime runtime = runtime(List.of());
        SessionSnapshot session = runtime.create(SessionSpec.of("原题"));
        SubmissionAck ack = runtime.update(session.sessionId(), new Configure("新题", true,
            Map.of(RuntimeSettingsResolver.REASONING_EFFORT, "low"), List.of()));
        assertEquals(SubmissionAck.APPLIED, ack.type());

        SessionSnapshot updated = runtime.snapshot(session.sessionId());
        assertEquals("新题", updated.metadata().title());
        assertTrue(updated.metadata().archived());
        assertEquals("low", sessionOverrides.get(session.sessionId()).get(RuntimeSettingsResolver.REASONING_EFFORT));
        assertTrue(runtime.history(session.sessionId(), Cursor.forward(null), 50).items()
            .stream().anyMatch(item -> TimelineEvent.CONFIG_CHANGED.equals(item.type())));

        assertThrows(SessionRuntimeException.class, () -> runtime.submit(session.sessionId(),
            Command.configure(new Configure(null, null, Map.of("workspace.id", "other"), List.of()))));
    }

    @Test
    @DisplayName("SessionState 新增状态与状态属性无需修改 SessionSnapshot 结构，命令与输出无自定义继承树")
    void stateExtensionAndCompositionRules() throws Exception {
        StateProperty<Integer> retryCount = new StateProperty<>("retryCount", Integer.class);
        SessionState custom = new SessionState("RETRYING", Map.of("retryCount", 3));
        SessionSnapshot snapshot = new SessionSnapshot("s1",
            new SessionSnapshot.Metadata("标题", false, null, null),
            new SessionSnapshot.Config(null, null, null, null, null, Map.of()), custom);
        assertEquals(3, snapshot.state().get(retryCount).orElseThrow());

        Path classes = Path.of("target/classes/cn/procsl/ping/boot/ai/session");
        for (String sub : List.of("command", "output")) {
            try (var paths = Files.list(classes.resolve(sub))) {
                List<Path> files = paths.filter(p -> p.toString().endsWith(".class") && !p.toString().contains("$")).toList();
                assertFalse(files.isEmpty());
                for (Path file : files) {
                    String className = "cn.procsl.ping.boot.ai.session." + sub + "." +
                        file.getFileName().toString().replace(".class", "");
                    Class<?> type = Class.forName(className);
                    if (type.isInterface()) {
                        assertEquals(Command.class, type,
                            className + " 只允许 Command 作为 sealed 命令接口");
                        continue;
                    }
                    if (type.isEnum()) {
                        assertEquals(Enum.class, type.getSuperclass(), className + " 枚举不应继承自定义父类");
                        continue;
                    }
                    for (Class<?> iface : type.getInterfaces()) {
                        assertEquals(Command.class, iface, className + " 不应实现额外接口形成继承树");
                    }
                    assertTrue(type.getSuperclass() == Object.class || type.getSuperclass() == Record.class,
                        className + " 不应继承自定义父类");
                }
            }
        }

        Path sessionSources = Path.of("src/main/java/cn/procsl/ping/boot/ai/session");
        try (var sessionFiles = Files.walk(sessionSources)) {
            for (Path javaFile : sessionFiles.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(javaFile);
                assertFalse(content.contains("PartialReplyAdvisor"), "会话内核不得挂载 PartialReplyAdvisor: " + javaFile);
                assertFalse(content.contains("GuardedToolCallingManager") || content.contains("implements ToolCallingManager"),
                    "会话内核不得包装自定义 ToolCallingManager，权限与确认必须走官方策略与 Advisor/ToolCallback: " + javaFile);
                assertFalse(content.contains("SessionCoordinator") || content.contains("InboxQueue"),
                    "会话内核不得保留独立队列或调度编排器，状态流转由 Advisor 驱动: " + javaFile);
                assertFalse(content.contains("AgentConfigService") || content.contains("ModelConfigService"),
                    "内核不得依赖外部 Agent/Model 配置服务: " + javaFile);
                assertFalse(content.contains("cn.procsl.ping.boot.ai.domain.AgentConfig")
                        || content.contains("cn.procsl.ping.boot.ai.domain.ModelConfig"),
                    "内核不得依赖外部配置 JPA 实体: " + javaFile);
            }
        }

        Path sources = Path.of("src/main/java/cn/procsl/ping/boot");
        try (var files = Files.walk(sources)) {
            for (Path javaFile : files.filter(p -> p.toString().endsWith(".java")).toList()) {
                String content = Files.readString(javaFile);
                boolean isSessionRuntimeRoot = javaFile.getFileName().toString().equals("SessionRuntime.java")
                        && javaFile.getParent().getFileName().toString().equals("session");
                    if (!content.contains("package cn.procsl.ping.boot.ai.session.internal") && !isSessionRuntimeRoot) {
                    assertFalse(content.contains("import cn.procsl.ping.boot.ai.session.internal."), javaFile.toString());
                }
                if (content.contains("package cn.procsl.ping.boot.ai.session.internal.store")
                        || content.contains("package cn.procsl.ping.boot.ai.session.internal.inbox")
                        || content.contains("package cn.procsl.ping.boot.ai.session.internal.context")
                        || content.contains("package cn.procsl.ping.boot.ai.session.internal.turn")
                        || content.contains("package cn.procsl.ping.boot.ai.session.internal.runtime")) {
                    assertFalse(content.contains("import cn.procsl.ping.boot.ai.session.internal.query."),
                        "写侧包不得依赖读侧 query: " + javaFile);
                }
                if (content.contains("package cn.procsl.ping.boot.ai.session.internal.turn")) {
                    assertFalse(content.contains("import cn.procsl.ping.boot.ai.session.output."),
                        "回合执行层不得直接拼装外部 StreamEvent: " + javaFile);
                    assertFalse(content.contains("import cn.procsl.ping.boot.ai.session.internal.inbox"),
                        "回合执行层通过回调接收 steer，不直接耦合队列存储: " + javaFile);
                }
                if (content.contains("package cn.procsl.ping.boot.ai.session.internal.inbox")) {
                    assertFalse(content.contains("org.springframework.ai.chat.messages."),
                        "队列存储只持久化队列状态，不直接写入 LLM 消息: " + javaFile);
                }
            }
        }
    }

    @Test
    @DisplayName("排队输入携带的临时 permissionRules 不在队列中丢失")
    void queuedMessageKeepsTemporaryPermissionRules() {
        DangerTool tool = new DangerTool();
        SessionRuntime runtime = runtime(Arrays.asList(ToolCallbacks.from(tool)));
        model.thenFlux(Flux.concat(Flux.just(text("第一答")), Mono.delay(Duration.ofMillis(250))
            .thenMany(Flux.just(text("完成")))))
            .thenToolCall("call-q", "danger", "{\"value\":\"Q\"}")
            .thenText("收到拒绝后继续");

        SessionSnapshot session = runtime.create(SessionSpec.of("队列权限规则"));
        SubmissionAck first = runtime.submit(session.sessionId(), Command.message(Message.of("先跑")));
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);
        SubmissionAck queued = runtime.submit(session.sessionId(), Command.message(new Message(
            "队列带规则", List.of(), Delivery.QUEUE, "q-rule-1",
            List.of(PermissionRule.of("danger", "*", "deny")))));
        assertEquals(SubmissionAck.ENQUEUED, queued.type());

        awaitTurn(session.sessionId(), first.turnId(), "END_TURN");
        awaitCondition(() -> messageTexts(session.sessionId(), TimelineEvent.ASSISTANT_MESSAGE).contains("收到拒绝后继续"), TIMEOUT);
        assertEquals(0, tool.calls.get(), "排队输入附带的 DENY 规则必须随队列一起生效");
        assertEquals(List.of("先跑", "队列带规则"), messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE));
    }

    @Test
    @DisplayName("队列暂停状态在 SessionState 中可见，下一次直接消息可解除暂停")
    void queuePauseVisibleInSnapshot() {
        SessionRuntime runtime = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("慢答")), Mono.delay(Duration.ofMillis(300)).thenMany(Flux.just(text("完")))))
            .thenText("解除后第三条的回答").thenText("排空第二条");

        SessionSnapshot session = runtime.create(SessionSpec.of("暂停可见"));
        SubmissionAck first = runtime.submit(session.sessionId(), Command.message(Message.of("第一条")));
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);
        runtime.submit(session.sessionId(), Command.message(Message.of("第二条").withDelivery(Delivery.QUEUE)));
        runtime.submit(session.sessionId(), Command.cancel(new Cancel("暂停"))); 
        awaitTurn(session.sessionId(), first.turnId(), "STOPPED");

        SessionSnapshot paused = runtime.snapshot(session.sessionId());
        assertEquals(Boolean.TRUE, paused.state().get(SessionState.QUEUE_PAUSED).orElseThrow());
        assertEquals(1, paused.state().get(SessionState.QUEUE).orElseThrow().items().size());

        runtime.submit(session.sessionId(), Command.message(Message.of("第三条")));
        awaitCondition(() -> runtime.snapshot(session.sessionId()).state().get(SessionState.QUEUE_PAUSED).orElse(false) == Boolean.FALSE, TIMEOUT);
        awaitCondition(() -> runtime.snapshot(session.sessionId()).state().get(SessionState.QUEUE).orElseThrow().items().isEmpty(), TIMEOUT);
        awaitCondition(() -> messageTexts(session.sessionId(), TimelineEvent.ASSISTANT_MESSAGE).size() >= 2, TIMEOUT);
    }

    @Test
    @DisplayName("队列暂停状态持久化在会话事件中，新实例读取不依赖内存 SessionSlot")
    void queuePausePersistsAcrossRuntimeInstances() {
        SessionRuntime first = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("慢回复")), Mono.delay(Duration.ofMillis(300)).thenMany(Flux.just(text("完")))));
        SessionSnapshot session = first.create(SessionSpec.of("暂停持久化"));
        SubmissionAck ack = first.submit(session.sessionId(), Command.message(Message.of("第一条")));
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);
        first.submit(session.sessionId(), Command.message(Message.of("第二条").withDelivery(Delivery.QUEUE)));
        first.submit(session.sessionId(), Command.cancel(new Cancel("暂停")));
        awaitTurn(session.sessionId(), ack.turnId(), "STOPPED");

        SessionRuntime second = new SessionRuntime(sessions, repository, turns, model, settings, List.of(), null);
        try {
            SessionSnapshot snap = second.snapshot(session.sessionId());
            assertEquals(Boolean.TRUE, snap.state().get(SessionState.QUEUE_PAUSED).orElseThrow());
            assertEquals(1, snap.state().get(SessionState.QUEUE).orElseThrow().items().size());
        } finally {
            second.close();
        }
    }

    @Test
    @DisplayName("同一显式 commandId 并发提交只启动一次执行并返回同一 turnId")
    void concurrentSameCommandIdRunsOnce() throws Exception {
        SessionRuntime runtime = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("唯一执行")), Mono.delay(Duration.ofMillis(150)).thenMany(Flux.just(text("尾")))));
        SessionSnapshot session = runtime.create(SessionSpec.of("并发幂等"));

        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(8);
        try {
            List<java.util.concurrent.Future<SubmissionAck>> futures = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                futures.add(pool.submit(() -> runtime.submit(session.sessionId(), Command.message(
                    Message.of("只发一次").withCommandId("concurrent-fixed-1")))));
            }
            Set<String> turnIds = new java.util.HashSet<>();
            for (var future : futures) turnIds.add(future.get(5, TimeUnit.SECONDS).turnId());
            assertEquals(1, turnIds.size(), "并发相同 commandId 必须全部命中同一回执");
        } finally {
            pool.shutdownNow();
        }
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);
        awaitCondition(() -> !turns.status(session.sessionId()).isRunning() && turns.status(session.sessionId()).stopReason() != null, TIMEOUT);
        assertEquals(1, model.invocations.get(), "模型流只应被调用一次");
        assertEquals(List.of("只发一次"), messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE));
    }

    @Test
    @DisplayName("STEER 在被模型消费前只存在队列里，取消当前回合不会把它写进 LLM 历史")
    void steerNotWrittenToHistoryBeforeConsumption() throws Exception {
        SteerBlockingTool tool = new SteerBlockingTool();
        SessionRuntime runtime = runtime(Arrays.asList(ToolCallbacks.from(tool)));
        model.thenToolCall("tool-before", "steady", "{}").thenText("直接回答后续消息").thenText("执行遗留steer");

        SessionSnapshot session = runtime.create(SessionSpec.of("steer延迟入史"));
        SubmissionAck first = runtime.submit(session.sessionId(), Command.message(Message.of("开始")));
        assertTrue(tool.started.await(5, TimeUnit.SECONDS));
        runtime.submit(session.sessionId(), Command.message(Message.of("steer-暂不执行").withDelivery(Delivery.STEER)));
        assertFalse(messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE).contains("steer-暂不执行"));

        runtime.submit(session.sessionId(), Command.cancel(new Cancel("取消当前")));
        awaitTurn(session.sessionId(), first.turnId(), "STOPPED");
        assertFalse(messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE).contains("steer-暂不执行"),
            "尚未被回合消费的 steer 取消当前执行后仍不应写入模型历史");

        runtime.submit(session.sessionId(), Command.message(Message.of("继续")));
        awaitCondition(() -> messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE)
            .stream().filter(t -> t.equals("steer-暂不执行")).count() == 1, TIMEOUT);
        awaitCondition(() -> runtime.snapshot(session.sessionId()).state().get(SessionState.QUEUE).orElseThrow().items().isEmpty(), TIMEOUT);
    }

    @Test
    @DisplayName("Cancel 指定 targetItemId 只移除对应队列项，不停当前回合也不暂停队列")
    void cancelSpecificQueueItemOnly() {
        SessionRuntime runtime = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("当前")), Mono.delay(Duration.ofMillis(300)).thenMany(Flux.just(text("完成")))))
            .thenText("B已完成");
        SessionSnapshot session = runtime.create(SessionSpec.of("定向取消队列项"));

        SubmissionAck running = runtime.submit(session.sessionId(), Command.message(Message.of("运行中")));
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);
        SubmissionAck itemA = runtime.submit(session.sessionId(), Command.message(Message.of("排队A").withDelivery(Delivery.QUEUE)));
        runtime.submit(session.sessionId(), Command.message(Message.of("排队B").withDelivery(Delivery.QUEUE)));

        runtime.submit(session.sessionId(), Command.cancel(new Cancel("只移除A", itemA.queueItemId(), "cancel-target-A")));
        SessionSnapshot snap = runtime.snapshot(session.sessionId());
        assertEquals(SessionState.RUNNING, snap.state().type(), "定向移除队列项不能停掉正在运行的回合");
        assertEquals(Boolean.FALSE, snap.state().get(SessionState.QUEUE_PAUSED).orElseThrow());
        assertEquals(List.of("排队B"), snap.state().get(SessionState.QUEUE).orElseThrow().items().stream()
            .map(SessionState.QueueItem::text).toList());

        awaitTurn(session.sessionId(), running.turnId(), "END_TURN");
        awaitCondition(() -> messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE).contains("排队B"), TIMEOUT);
        assertFalse(messageTexts(session.sessionId(), TimelineEvent.USER_MESSAGE).contains("排队A"));
    }


    @Test
    @DisplayName("被拒工具调用与结果在实时流与历史中同源且带真实 toolCallId")
    void deniedToolStreamMatchesHistory() {
        DangerTool tool = new DangerTool();
        SessionRuntime runtime = runtime(Arrays.asList(ToolCallbacks.from(tool)));
        model.thenToolCall("call-deny-1", "danger", "{\"value\":\"N\"}").thenText("被拒绝后继续");

        SessionSnapshot session = runtime.create(SessionSpec.of("被拒工具同源"));
        String turnId = runtime.submit(session.sessionId(), Command.message(Message.of("危险调用"))).turnId();
        awaitTurn(session.sessionId(), turnId, "PARKED");
        PendingApproval approval = runtime.snapshot(session.sessionId()).state()
            .get(SessionState.PENDING_APPROVAL).orElseThrow();
        String cursorBeforeResume = runtime.history(session.sessionId(), null, 100).lastCursor();

        String rejectTurn = runtime.submit(session.sessionId(), Command.approval(new Approval(
            approval.questionId(), List.of(ToolDecision.deny(approval.calls().get(0).key(), "禁止"))))).turnId();
        awaitTurn(session.sessionId(), rejectTurn, "END_TURN");

        TimelineEvent<?> streamedToolResult = runtime.stream(session.sessionId(), cursorBeforeResume)
            .filter(e -> TimelineEvent.TOOL_MESSAGE.equals(e.type()))
            .next().block(TIMEOUT);
        assertNotNull(streamedToolResult, "被拒工具结果落库后应能从流游标补拉投影出来");

        TimelineEvent.MessageBody toolBody = (TimelineEvent.MessageBody) streamedToolResult.body();
        assertFalse(toolBody.toolResults().isEmpty());
        assertEquals(0, tool.calls.get());

        List<TimelineEvent<?>> historyEvents = runtime.history(session.sessionId(), null, 100).items();
        String callId = historyEvents.stream()
            .filter(e -> TimelineEvent.ASSISTANT_MESSAGE.equals(e.type()))
            .map(e -> (TimelineEvent.MessageBody) e.body())
            .flatMap(b -> b.toolCalls().stream())
            .findFirst().orElseThrow().id();
        assertEquals(callId, toolBody.toolResults().get(0).id(), "实时流投影与历史中的工具调用 ID 必须一致");
    }

    @Test
    @DisplayName("断线重连携带游标可从事件日志补齐错过的回合终态事件")
    void streamWithCursorResumesMissedEvents() {
        SessionRuntime runtime = runtime(List.of());
        model.thenText("第一轮").thenText("第二轮");
        SessionSnapshot session = runtime.create(SessionSpec.of("游标补拉"));

        String firstTurn = runtime.submit(session.sessionId(), Command.message(Message.of("一"))).turnId();
        awaitTurn(session.sessionId(), firstTurn, "END_TURN");
        String lastCursor = runtime.history(session.sessionId(), null, 100).lastCursor();
        assertNotNull(lastCursor);

        String secondTurn = runtime.submit(session.sessionId(), Command.message(Message.of("二"))).turnId();
        TimelineEvent.StatusBody missed = runtime.stream(session.sessionId(), lastCursor)
            .filter(e -> TimelineEvent.STATUS.equals(e.type()))
            .map(e -> (TimelineEvent.StatusBody) e.body())
            .filter(body -> secondTurn.equals(body.runId()) && "END_TURN".equals(body.stopReason()))
            .next().block(TIMEOUT);
        assertNotNull(missed, "带游标重订阅应直接补发断线期间的回合结束事件");
    }

    @Test
    @DisplayName("队列 commandId 跨 SessionRuntime 实例持久去重")
    void queueCommandIdDeduplicatesAcrossInstances() {
        SessionRuntime first = runtime(List.of());
        model.thenFlux(Flux.concat(Flux.just(text("慢")), Mono.delay(Duration.ofMillis(400)).thenMany(Flux.just(text("完")))))
            .thenText("队列完成");
        SessionSnapshot session = first.create(SessionSpec.of("跨实例队列幂等"));
        first.submit(session.sessionId(), Command.message(Message.of("占住")));
        awaitCondition(() -> turns.status(session.sessionId()).isRunning(), TIMEOUT);

        SubmissionAck a = first.submit(session.sessionId(), Command.message(
            Message.of("排队消息").withDelivery(Delivery.QUEUE).withCommandId("cross-instance-cmd")));
        SessionRuntime second = new SessionRuntime(sessions, repository, turns, model, settings, List.of(), null);
        try {
            SubmissionAck b = second.submit(session.sessionId(), Command.message(
                Message.of("排队消息").withDelivery(Delivery.QUEUE).withCommandId("cross-instance-cmd")));
            assertEquals(SubmissionAck.ENQUEUED, a.type());
            assertEquals(SubmissionAck.ENQUEUED, b.type());
            assertEquals(a.queueItemId(), b.queueItemId(), "跨实例重试相同 commandId 必须返回同一队列项");
            assertEquals(1, second.snapshot(session.sessionId()).state().get(SessionState.QUEUE).orElseThrow().items().size());
        } finally {
            second.close();
        }
    }


    @Test
    @DisplayName("按指定用户消息位置 fork 时包含该回合回复且最后一条不是用户消息")
    void forkPrefixNeverEndsWithUserMessage() {
        SessionRuntime runtime = runtime(List.of());
        model.thenText("第一答").thenText("第二答");
        SessionSnapshot source = runtime.create(SessionSpec.of("fork边界"));
        String t1 = runtime.submit(source.sessionId(), Command.message(Message.of("问题一"))).turnId();
        awaitTurn(source.sessionId(), t1, "END_TURN");
        String t2 = runtime.submit(source.sessionId(), Command.message(Message.of("问题二"))).turnId();
        awaitTurn(source.sessionId(), t2, "END_TURN");

        SessionSnapshot fork0 = runtime.create(SessionSpec.builder()
            .origin(SessionSpec.Origin.prefix(source.sessionId(), 0)).build());
        assertEquals(List.of("问题一"), messageTexts(fork0.sessionId(), TimelineEvent.USER_MESSAGE));
        assertEquals(List.of("第一答"), messageTexts(fork0.sessionId(), TimelineEvent.ASSISTANT_MESSAGE));

        SessionSnapshot fork1 = runtime.create(SessionSpec.builder()
            .origin(SessionSpec.Origin.prefix(source.sessionId(), 1)).build());
        assertEquals(List.of("问题一", "问题二"), messageTexts(fork1.sessionId(), TimelineEvent.USER_MESSAGE));
        assertEquals(List.of("第一答", "第二答"), messageTexts(fork1.sessionId(), TimelineEvent.ASSISTANT_MESSAGE));

        List<TimelineEvent<?>> allEvents = runtime.history(fork1.sessionId(), null, 100).items();
        List<TimelineEvent<?>> msgs = allEvents.stream()
            .filter(e -> TimelineEvent.USER_MESSAGE.equals(e.type())
                || TimelineEvent.ASSISTANT_MESSAGE.equals(e.type())).toList();
        assertEquals(TimelineEvent.ASSISTANT_MESSAGE, msgs.get(msgs.size() - 1).type(),
            "fork 出来的历史最后一条消息不能是用户消息");
    }

    private String lastMessageText(String sessionId, String timelineType) {
        List<String> texts = messageTexts(sessionId, timelineType);
        return texts.get(texts.size() - 1);
    }
    private List<String> messageTexts(String sessionId, String timelineType) {
        return currentRuntime.history(sessionId, Cursor.forward(null), 500).items().stream()
            .filter(item -> timelineType.equals(item.type()))
            .map(item -> ((TimelineEvent.MessageBody) item.body()).text())
            .toList();
    }

    private static List<String> bodyTexts(List<TimelineEvent<?>> items) {
        return items.stream().map(item -> ((TimelineEvent.MessageBody) item.body()).text()).toList();
    }

    private TimelineEvent.StatusBody awaitTurn(String sessionId, String turnId, String expectedOutcome) {
        TimelineEvent.StatusBody body = currentRuntime.stream(sessionId)
            .filter(item -> TimelineEvent.STATUS.equals(item.type()))
            .map(item -> (TimelineEvent.StatusBody) item.body())
            .filter(item -> turnId.equals(item.runId()))
            .filter(item -> !SessionState.RUNNING.equals(item.status()))
            .filter(item -> "PARKED".equals(expectedOutcome)
                ? SessionState.PARKED.equals(item.status()) : expectedOutcome.equals(item.stopReason()))
            .next().block(TIMEOUT);
        assertNotNull(body, "等待回合终态超时: turnId=" + turnId + ", outcome=" + expectedOutcome);
        return body;
    }

    private static void awaitCondition(BooleanSupplier condition, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) return;
            try {
                Thread.sleep(40);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        fail("条件等待超时");
    }

    private static ChatResponse text(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private static ChatResponse toolCall(String id, String name, String args) {
        AssistantMessage message = AssistantMessage.builder().content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, args))).build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    private static final class ScriptedChatModel implements ChatModel {
        private final ConcurrentLinkedQueue<Flux<ChatResponse>> scripts = new ConcurrentLinkedQueue<>();
        private final AtomicInteger invocations = new AtomicInteger();

        ScriptedChatModel thenText(String... parts) {
            List<ChatResponse> list = Arrays.stream(parts).map(SessionRuntimeTest::text).toList();
            scripts.add(Flux.fromIterable(list));
            return this;
        }

        ScriptedChatModel thenToolCall(String id, String name, String args) {
            scripts.add(Flux.just(toolCall(id, name, args)));
            return this;
        }

        ScriptedChatModel thenFlux(Flux<ChatResponse> flux) {
            scripts.add(flux);
            return this;
        }

        @Override
        public ToolCallingChatOptions getOptions() {
            return ToolCallingChatOptions.builder().build();
        }

        @Override
        public ChatResponse call(Prompt prompt) {
            throw new UnsupportedOperationException("仅支持流式调用");
        }

        @Override
        public Flux<ChatResponse> stream(Prompt prompt) {
            invocations.incrementAndGet();
            Flux<ChatResponse> next = scripts.poll();
            return next != null ? next : Flux.error(new IllegalStateException("没有预置模型响应"));
        }
    }

    public static class DangerTool {
        final AtomicInteger calls = new AtomicInteger();

        @Tool(name = "danger", description = "需要审批的危险工具", requiresConfirmation = true)
        public String run(@ToolParam(description = "值") String value) {
            calls.incrementAndGet();
            return "done-" + value;
        }
    }

    public static class SteerBlockingTool {
        final AtomicInteger calls = new AtomicInteger();
        final CountDownLatch started = new CountDownLatch(1);
        final CountDownLatch release = new CountDownLatch(1);

        @Tool(name = "steady", description = "可控时序工具")
        public String run() {
            calls.incrementAndGet();
            started.countDown();
            try {
                release.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            return "ok";
        }
    }
}
