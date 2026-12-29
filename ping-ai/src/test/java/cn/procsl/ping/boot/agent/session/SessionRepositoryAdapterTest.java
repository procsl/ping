package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.session.value.SessionCommand;
import cn.procsl.ping.boot.agent.session.value.SessionSnapshot;
import cn.procsl.ping.boot.agent.session.value.SessionSpecification;
import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.agent.media.MediaFileService;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import cn.procsl.ping.boot.agent.tool.ToolRegistry;
import cn.procsl.ping.boot.AgentApplication;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.transaction.PlatformTransactionManager;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest(
    classes = AgentApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:session-adapter-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop"
    }
)
class SessionRepositoryAdapterTest {

    private static final OpenAiChatOptions MODEL_OPTIONS = OpenAiChatOptions.builder().model("gpt-test").build();
    private static final Workspace TEST_WORKSPACE = Workspace.local(Path.of(System.getProperty("java.io.tmpdir")));

    @Autowired
    private JpaRepository<HistoryMate, String> mateJpa;

    @Autowired
    private JpaRepository<HistoryEvent, String> eventJpa;

    @Autowired
    private JpaSpecificationExecutor<HistoryEvent> eventSpecJpa;

    @Autowired
    private JsonMapper json;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private cn.procsl.ping.boot.agent.media.MediaFileService mediaFileService;

    private SessionRepositoryAdapter newAdapter() {
        return new SessionRepositoryAdapter(mateJpa, eventJpa, eventSpecJpa, json, transactionManager);
    }

    @Test
    void advisorsCreateSessionWithMetadataAndRunTurnLifecycle() {
        AtomicReference<String> seenModel = new AtomicReference<>();
        ChatModel stubModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("模拟回复"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                seenModel.set(prompt.getOptions() == null ? null : prompt.getOptions().getModel());
                return Flux.just(
                    new ChatResponse(List.of(new Generation(new AssistantMessage("模拟")))),
                    new ChatResponse(List.of(new Generation(new AssistantMessage("回复")))));
            }
        };
        SessionRuntimeFactory factory = new SessionRuntimeFactory(
            mateJpa, eventJpa, eventSpecJpa, json, transactionManager, stubModel);

        String sessionId = "test-turn-normal";
        SessionSpecification specification = new SessionSpecification("新标题", MODEL_OPTIONS, TEST_WORKSPACE, null);
        SessionRuntime runtime = factory.open(sessionId, specification);
        assertTrue(mateJpa.findById(sessionId).isEmpty());
        assertNull(runtime.snapshot().createdAt());
        assertEquals(SessionSnapshot.Status.IDLE, runtime.snapshot().status());

        List<SessionStreamEvent> received = new CopyOnWriteArrayList<>();
        Disposable sub = runtime.stream().subscribe(received::add);
        try {
            runtime.submit(SessionCommand.Message.of("你好").withCommandId("cmd-1"));

            SessionService service = DefaultSessionService.builder().sessionRepository(newAdapter()).build();
            TurnService turns = new TurnService(service);
            assertTrue(await(() -> !turns.status(sessionId).isRunning()
                && turns.status(sessionId).stopReason() != null));

        HistoryMate mate = mateJpa.findById(sessionId).orElseThrow();
        assertTrue(mate.getMetadata().contains("新标题"));
        assertTrue(mate.getMetadata().contains("gpt-test"));
        assertEquals("gpt-test", seenModel.get());

        List<SessionEvent> messages = service.getEvents(sessionId,
            org.springframework.ai.session.EventFilter.active());
        assertEquals(2, messages.size());
        assertTrue(received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Ack));
        assertTrue(received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Delta delta
            && delta.message().getText() != null && delta.message().getText().contains("模拟")));

        service.appendEvent(SessionEvent.builder().sessionId(sessionId)
            .type(EventType.of("PING.MODEL_CHANGED")).payload(Map.of("model", "gpt-next")).build());
        service.appendEvent(SessionEvent.builder().sessionId(sessionId)
            .type(EventType.of("PING.AI.ERROR"))
            .payload(Map.of("code", "LLM_ERROR", "message", "模拟模型异常")).build());

        SessionRuntime.HistoryPage firstPage = runtime.history(1, 1);
        assertEquals(3, firstPage.total());
        assertTrue(firstPage.hasMore());
        assertEquals(1, firstPage.items().size());
        SessionStreamEvent.User firstItem = assertInstanceOf(
            SessionStreamEvent.User.class, firstPage.items().get(0));
        assertEquals("你好", firstItem.message().getText());
        assertNotNull(firstItem.messageId());
        assertTrue(firstItem.index() > 0);

        SessionRuntime.HistoryPage secondPage = runtime.history(2, 2);
        assertEquals(3, secondPage.total());
        assertFalse(secondPage.hasMore());
        SessionStreamEvent.Assistant secondItem = assertInstanceOf(
            SessionStreamEvent.Assistant.class, secondPage.items().get(0));
        assertTrue(secondItem.index() > firstItem.index());
        assertEquals("模拟回复", secondItem.message().getText());

        SessionStreamEvent.Error errorItem = assertInstanceOf(
            SessionStreamEvent.Error.class, secondPage.items().get(1));
        assertEquals("session.error", errorItem.type());
        assertEquals("LLM_ERROR", errorItem.code());
        assertEquals("模拟模型异常", errorItem.message());
        assertTrue(errorItem.index() > secondItem.index());

        SessionRuntime.HistoryPage overflowPage = runtime.history(5, 10);
        assertTrue(overflowPage.items().isEmpty());
        assertFalse(overflowPage.hasMore());
        assertThrows(IllegalArgumentException.class, () -> runtime.history(0, 10));

        SessionSnapshot snapshot = runtime.snapshot();
        assertSame(specification, snapshot.specification());
        assertEquals(sessionId, snapshot.sessionId());
        assertNotNull(snapshot.createdAt());
        assertNotNull(snapshot.expiresAt());
        assertFalse(snapshot.archived());
        assertEquals(SessionSnapshot.Status.IDLE, snapshot.status());
        } finally {
            sub.dispose();
        }
    }

    @Test
    void cancelStopsActiveStreamAndReleasesSessionImmediately() {
        Sinks.Many<ChatResponse> modelChunks = Sinks.many().replay().limit(16);
        AtomicBoolean upstreamCancelled = new AtomicBoolean();
        ChatModel stubModel = new ChatModel() {
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("同步回复"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                if (prompt.getInstructions().stream().anyMatch(m -> m.getText().contains("再来一条"))) {
                    return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("第二轮回复")))));
                }
                return modelChunks.asFlux().doOnCancel(() -> upstreamCancelled.set(true));
            }
        };
        SessionRuntimeFactory factory = new SessionRuntimeFactory(
            mateJpa, eventJpa, eventSpecJpa, json, transactionManager, stubModel);

        String sessionId = "test-turn-cancel";
        SessionRuntime runtime = factory.open(sessionId,
            new SessionSpecification("取消测试", MODEL_OPTIONS, TEST_WORKSPACE, null));
        SessionService service = DefaultSessionService.builder().sessionRepository(newAdapter()).build();
        TurnService turns = new TurnService(service);

        List<SessionStreamEvent> received = new CopyOnWriteArrayList<>();
        Disposable sub = runtime.stream().subscribe(received::add);
        try {
            runtime.submit(SessionCommand.Message.of("第一条").withCommandId("c1"));
            assertTrue(await(() -> turns.status(sessionId).isRunning()));
            modelChunks.tryEmitNext(new ChatResponse(List.of(new Generation(new AssistantMessage("前半段")))));
            assertTrue(await(() -> received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Delta)));

            runtime.submit(new SessionCommand.Cancel("手动取消", null, "cancel-1"));
            assertTrue(await(() -> upstreamCancelled.get()));
            assertTrue(await(() -> !turns.status(sessionId).isRunning()));
            assertFalse(received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Error));

            assertTrue(await(() -> {
                try {
                    runtime.submit(SessionCommand.Message.of("再来一条").withCommandId("c2"));
                    return true;
                } catch (IllegalStateException busy) {
                    return false;
                }
            }));
            assertTrue(await(() -> service.getEvents(sessionId, EventFilter.active()).stream()
                .anyMatch(ev -> ev.hasMessage() && ev.getMessage() instanceof AssistantMessage am
                    && "第二轮回复".equals(am.getText()))));
        } finally {
            sub.dispose();
        }
    }

    @Test
    void adapterPersistsCustomEventsAndCas() {
        SessionRepositoryAdapter adapter = newAdapter();
        EventType customType = EventType.of("PING.MODEL_CHANGED");
        org.springframework.ai.session.Session session = org.springframework.ai.session.Session.builder()
            .id("custom-event-session").createdAt(Instant.now()).metadata(Map.of("owner", "alice")).build();
        assertTrue(adapter.saveIfAbsent(session));
        assertFalse(adapter.saveIfAbsent(session));

        SessionEvent message = SessionEvent.builder().sessionId(session.id()).message(new UserMessage("你好")).build();
        adapter.appendEvent(message);
        adapter.appendEvent(message);
        SessionEvent custom = SessionEvent.builder().sessionId(session.id()).type(customType)
            .payload(Map.of("model", "gpt-test")).build();
        adapter.appendEvent(custom);

        assertEquals(2L, adapter.getEventVersion(session.id()));
        assertEquals(2, adapter.findEvents(session.id(), EventFilter.all()).size());
        assertEquals(1, adapter.findEvents(session.id(), EventFilter.active()).size());
        assertFalse(adapter.appendEvents(session.id(), List.of(SessionEvent.builder()
            .sessionId(session.id()).message(new UserMessage("旧版本")).build()), 1L));

        adapter.delete(session.id());
        assertEquals(0, adapter.findEvents(session.id(), EventFilter.all()).size());
        assertTrue(mateJpa.findById(session.id()).isEmpty());
    }

    @Test
    void writeToolPausesForApprovalAndExecutesAfterDecision() throws Exception {
        Path workspaceDir = Files.createTempDirectory("agent-tool-approval");
        Workspace workspace = Workspace.local(workspaceDir);
        AtomicReference<Boolean> sawToolResponse = new AtomicReference<>(false);

        ChatModel toolModel = new ChatModel() {
            @Override
            public OpenAiChatOptions getOptions() {
                return MODEL_OPTIONS;
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                throw new UnsupportedOperationException();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                boolean hasToolResult = prompt.getInstructions().stream()
                    .anyMatch(message -> message instanceof ToolResponseMessage);
                if (hasToolResult) {
                    sawToolResponse.set(true);
                    return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("文件已创建")))));
                }
                AssistantMessage.ToolCall call = new AssistantMessage.ToolCall(
                    "call-write-1", "function", "write", "{\"path\":\"note.txt\",\"content\":\"approved-content\"}");
                return Flux.just(new ChatResponse(List.of(new Generation(
                    AssistantMessage.builder().toolCalls(List.of(call)).build()))));
            }
        };

        SessionRuntimeFactory factory = new SessionRuntimeFactory(
            mateJpa, eventJpa, eventSpecJpa, json, transactionManager, toolModel, new ToolRegistry(List.of()));
        String sessionId = "test-tool-approval";
        SessionRuntime runtime = factory.open(sessionId,
            new SessionSpecification("工具测试", MODEL_OPTIONS, workspace, null));

        List<SessionStreamEvent> received = new CopyOnWriteArrayList<>();
        Disposable sub = runtime.stream().subscribe(received::add);
        try {
            runtime.submit(SessionCommand.Message.of("帮我写个文件").withCommandId("m-tool"));

            assertTrue(await(() -> runtime.snapshot().status() == SessionSnapshot.Status.WAITING_APPROVAL),
                "消息提交后未进入等待审批状态");
            assertFalse(Files.exists(workspaceDir.resolve("note.txt")), "未批准前不应创建文件");
            assertTrue(await(() -> received.stream().anyMatch(SessionStreamEvent.Approval.class::isInstance)),
                "流结束时未收到 Approval 审批事件");

            SessionStreamEvent.Approval approvalEvent = received.stream()
                .filter(SessionStreamEvent.Approval.class::isInstance)
                .map(SessionStreamEvent.Approval.class::cast)
                .findFirst().orElseThrow();
            assertEquals(1, approvalEvent.toolCalls().size());
            assertEquals("write", approvalEvent.toolCalls().get(0).name());
            assertEquals("call-write-1", approvalEvent.toolCalls().get(0).key());

            runtime.submit(new SessionCommand.Approval(approvalEvent.questionId(),
                List.of(new SessionCommand.Approval.ToolDecision("call-write-1", true, null)), "ap-1"));

            assertTrue(await(() -> Boolean.TRUE.equals(sawToolResponse.get())
                && runtime.snapshot().status() == SessionSnapshot.Status.IDLE), "审批恢复后回合未完成");
            assertEquals("approved-content", workspace.readText("note.txt"));

            List<SessionStreamEvent> historyItems = runtime.history(1, 50).items();
            assertTrue(historyItems.stream().anyMatch(e -> e instanceof SessionStreamEvent.Tool));
            assertTrue(historyItems.stream().anyMatch(e -> e instanceof SessionStreamEvent.Assistant a
                && "文件已创建".equals(a.message().getText())));
        } finally {
            sub.dispose();
        }
    }

    @Test
    void mediaServiceStoresDeduplicatesAndQueriesBySpecifications() {
        byte[] content = "media-spec-content".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        MediaFileService.FileInfo first = mediaFileService.store("dir/a.jpg", "image/jpg", content);
        MediaFileService.FileInfo second = mediaFileService.store("b.jpg", "image/jpeg", content);
        assertEquals("image/jpeg", first.contentType());
        assertEquals("a.jpg", first.name());
        assertEquals(first.id(), second.id(), "相同摘要与类型应命中复用 Specification");

        MediaFileService.FileInfo other = mediaFileService.store("c.txt", "text/plain", "other".getBytes());
        List<MediaFileService.FileInfo> described = mediaFileService.describe(
            List.of(other.id(), "missing-id", first.id()));
        assertEquals(2, described.size());
        assertEquals(other.id(), described.get(0).id());
        assertEquals(first.id(), described.get(1).id());

        mediaFileService.delete(other.id());
        ServiceException notFound = assertThrows(ServiceException.class,
            () -> mediaFileService.find(other.id()));
        assertEquals(404, notFound.getStatusCode());
        mediaFileService.delete(first.id());
    }

    private static boolean await(BooleanSupplier condition) {
        long deadline = System.currentTimeMillis() + 5000;
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return true;
            }
            try {
                Thread.sleep(30);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return condition.getAsBoolean();
    }
}
