package cn.procsl.ping.boot.agent.session;

import cn.procsl.ping.boot.agent.model.AgentModelProviderRegistry;
import cn.procsl.ping.boot.agent.model.AnthropicModelProvider;
import cn.procsl.ping.boot.agent.model.ModelSelection;
import cn.procsl.ping.boot.agent.model.ResolvedModel;
import cn.procsl.ping.boot.agent.session.domain.SessionMetadata;
import cn.procsl.ping.boot.agent.session.domain.StoredSessionEvent;
import cn.procsl.ping.boot.agent.session.repository.SessionMetadataLockRepository;
import cn.procsl.ping.boot.agent.session.value.SessionHistoryPage;
import cn.procsl.ping.boot.agent.session.value.SessionSnapshot;
import cn.procsl.ping.boot.agent.session.value.SessionStreamEvent;
import cn.procsl.ping.boot.agent.tool.AgentToolRegistry;
import cn.procsl.ping.boot.AgentApplication;
import cn.procsl.ping.boot.agent.session.replay.ProviderStreamReplayServer;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicChatProperties;
import org.springframework.ai.model.anthropic.autoconfigure.AnthropicConnectionProperties;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallDecision;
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

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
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
    private JpaRepository<SessionMetadata, String> mateJpa;

    @Autowired
    private SessionMetadataLockRepository mateLocks;

    @Autowired
    private JpaRepository<StoredSessionEvent, String> eventJpa;

    @Autowired
    private JpaSpecificationExecutor<StoredSessionEvent> eventSpecJpa;

    @Autowired
    private JsonMapper json;

    @Autowired
    private PlatformTransactionManager transactionManager;

    @Autowired
    private AgentModelProviderRegistry modelProviders;

    private SessionRepositoryAdapter newAdapter() {
        return new SessionRepositoryAdapter(mateJpa, mateLocks, eventJpa, eventSpecJpa, json, transactionManager);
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
        AgentSessionFactory factory = new AgentSessionFactory(
            mateJpa, mateLocks, eventJpa, eventSpecJpa, json, transactionManager, stubModel);

        String sessionId = "test-turn-normal";
        AgentSession runtime = factory.create(sessionId, TEST_WORKSPACE, new ModelSelection(null, "gpt-test", null), "新标题");
        assertTrue(mateJpa.findById(sessionId).isEmpty());
        assertNull(runtime.snapshot().createdAt());
        assertEquals(SessionSnapshot.Status.IDLE, runtime.snapshot().status());

        List<SessionStreamEvent> received = new CopyOnWriteArrayList<>();
        Disposable sub = runtime.stream().subscribe(received::add);
        try {
            runtime.send("你好");

            SessionService service = DefaultSessionService.builder().sessionRepository(newAdapter()).build();
            TurnService turns = new TurnService(service);
            assertTrue(await(() -> !turns.status(sessionId).isRunning()
                && turns.status(sessionId).stopReason() != null));

        SessionMetadata mate = mateJpa.findById(sessionId).orElseThrow();
        assertTrue(mate.getMetadata().contains("新标题"));
        assertTrue(mate.getMetadata().contains("gpt-test"));
        assertTrue(mate.getMetadata().contains("ping.provider"));
        assertTrue(mate.getMetadata().contains("openai"));
        assertEquals("gpt-test", seenModel.get());

        List<SessionEvent> messages = service.getEvents(sessionId,
            org.springframework.ai.session.EventFilter.active());
        assertEquals(2, messages.size());
        assertTrue(received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Delta delta
            && delta.message().getText() != null && delta.message().getText().contains("模拟")));

        service.appendEvent(SessionEvent.builder().sessionId(sessionId)
            .type(EventType.of("PING.MODEL_CHANGED")).payload(Map.of("model", "gpt-next")).build());
        service.appendEvent(SessionEvent.builder().sessionId(sessionId)
            .type(EventType.of("PING.AI.ERROR"))
            .payload(Map.of("code", "LLM_ERROR", "message", "模拟模型异常")).build());

        SessionHistoryPage firstPage = runtime.history(1, 1);
        assertEquals(4, firstPage.total());
        assertTrue(firstPage.hasMore());
        assertEquals(1, firstPage.items().size());
        SessionStreamEvent.User firstItem = assertInstanceOf(
            SessionStreamEvent.User.class, firstPage.items().get(0));
        assertEquals("你好", firstItem.message().getText());
        assertNotNull(firstItem.messageId());
        assertTrue(firstItem.index() > 0);

        SessionHistoryPage secondPage = runtime.history(2, 2);
        assertEquals(4, secondPage.total());
        assertTrue(secondPage.hasMore());
        SessionStreamEvent.Assistant secondItem = assertInstanceOf(
            SessionStreamEvent.Assistant.class, secondPage.items().get(0));
        assertTrue(secondItem.index() > firstItem.index());
        assertEquals("模拟回复", secondItem.message().getText());
        SessionStreamEvent.TurnEnd turnEnd = assertInstanceOf(
            SessionStreamEvent.TurnEnd.class, secondPage.items().get(1));
        assertEquals(SessionStreamEvent.TurnEnd.COMPLETED, turnEnd.status());

        SessionHistoryPage thirdPage = runtime.history(4, 1);
        assertEquals(4, thirdPage.total());
        assertFalse(thirdPage.hasMore());
        SessionStreamEvent.Error errorItem = assertInstanceOf(
            SessionStreamEvent.Error.class, thirdPage.items().get(0));
        assertEquals("session.error", errorItem.type());
        assertEquals("LLM_ERROR", errorItem.code());
        assertEquals("模拟模型异常", errorItem.message());
        assertTrue(errorItem.index() > secondItem.index());

        List<SessionStreamEvent> replayed = new CopyOnWriteArrayList<>();
        Disposable replaySub = runtime.stream(0).subscribe(replayed::add);
        try {
            assertTrue(await(() -> replayed.stream().anyMatch(SessionStreamEvent.User.class::isInstance)
                && replayed.stream().anyMatch(SessionStreamEvent.TurnEnd.class::isInstance)
                && replayed.stream().anyMatch(SessionStreamEvent.Error.class::isInstance)));
        } finally {
            replaySub.dispose();
        }

        SessionHistoryPage overflowPage = runtime.history(5, 10);
        assertTrue(overflowPage.items().isEmpty());
        assertFalse(overflowPage.hasMore());
        assertThrows(IllegalArgumentException.class, () -> runtime.history(0, 10));

        SessionSnapshot snapshot = runtime.snapshot();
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
        AgentSessionFactory factory = new AgentSessionFactory(
            mateJpa, mateLocks, eventJpa, eventSpecJpa, json, transactionManager, stubModel);

        String sessionId = "test-turn-cancel";
        AgentSession runtime = factory.create(sessionId, TEST_WORKSPACE, new ModelSelection(null, "gpt-test", null), "取消测试");
        SessionService service = DefaultSessionService.builder().sessionRepository(newAdapter()).build();
        TurnService turns = new TurnService(service);

        List<SessionStreamEvent> received = new CopyOnWriteArrayList<>();
        Disposable sub = runtime.stream().subscribe(received::add);
        try {
            runtime.send("第一条");
            assertTrue(await(() -> turns.status(sessionId).isRunning()));
            modelChunks.tryEmitNext(new ChatResponse(List.of(new Generation(new AssistantMessage("前半段")))));
            assertTrue(await(() -> received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Delta)));

            runtime.cancel("手动取消");
            assertTrue(await(() -> upstreamCancelled.get()));
            assertTrue(await(() -> !turns.status(sessionId).isRunning()));
            assertFalse(received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Error));

            assertTrue(await(() -> {
                try {
                    runtime.send("再来一条");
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

        AgentSessionFactory factory = new AgentSessionFactory(
            mateJpa, mateLocks, eventJpa, eventSpecJpa, json, transactionManager, toolModel, new AgentToolRegistry(List.of()));
        String sessionId = "test-tool-approval";
        AgentSession runtime = factory.create(sessionId, workspace, new ModelSelection(null, "gpt-test", null), "工具测试");

        List<SessionStreamEvent> received = new CopyOnWriteArrayList<>();
        Disposable sub = runtime.stream().subscribe(received::add);
        try {
            runtime.send("帮我写个文件");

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

            runtime.approve(approvalEvent.questionId(),
                List.of(ToolCallDecision.allow("call-write-1")));

            assertTrue(await(() -> Boolean.TRUE.equals(sawToolResponse.get())
                && runtime.snapshot().status() == SessionSnapshot.Status.IDLE), "审批恢复后回合未完成");
            assertEquals("approved-content", workspace.readText("note.txt"));

            List<SessionStreamEvent> historyItems = runtime.history(1, 50).items();
            assertTrue(historyItems.stream().anyMatch(SessionStreamEvent.Approval.class::isInstance));
            assertTrue(historyItems.stream().anyMatch(SessionStreamEvent.ApprovalResult.class::isInstance));
            assertTrue(historyItems.stream().anyMatch(e -> e instanceof SessionStreamEvent.Approval approval
                && approval.toolCalls().stream().anyMatch(call -> "call-write-1".equals(call.key()))));
            assertTrue(historyItems.stream().anyMatch(e -> e instanceof SessionStreamEvent.ApprovalResult result
                && result.decisions().stream().anyMatch(decision ->
                    "call-write-1".equals(decision.toolCallId()) && decision.approved())));
            assertTrue(historyItems.stream().anyMatch(e -> e instanceof SessionStreamEvent.Assistant assistant
                && !assistant.message().getToolCalls().isEmpty()));
            assertTrue(historyItems.stream().anyMatch(e -> e instanceof SessionStreamEvent.Tool));
            assertTrue(historyItems.stream().anyMatch(e -> e instanceof SessionStreamEvent.Assistant a
                && "文件已创建".equals(a.message().getText())));
        } finally {
            sub.dispose();
        }
    }

    @Test
    void springWiresAllModelProviders() {
        assertTrue(this.modelProviders.providerIds().containsAll(List.of("openai", "anthropic", "ollama")));
        ResolvedModel resolved = this.modelProviders.resolve(ModelSelection.empty());
        assertEquals("openai", resolved.provider());
        assertNotNull(resolved.options().getModel());
        assertTrue(resolved.options().getModel().contains("hy4.1-flash"));
    }

    @Test
    void runsSessionThroughAnthropicReplayProvider() throws Exception {
        String sse = loadResource("anthropic-text.sse");
        try (ProviderStreamReplayServer server =
                 ProviderStreamReplayServer.sse("/v1/messages", sse, Duration.ZERO).start()) {
            AnthropicConnectionProperties connection = new AnthropicConnectionProperties();
            connection.setBaseUrl(server.baseUrl() + "/");
            connection.setApiKey("sk-ant-replay");
            connection.setMaxRetries(0);
            AnthropicChatProperties properties = new AnthropicChatProperties();
            properties.setModel("claude-haiku-4-5");
            properties.setMaxTokens(128);
            AnthropicModelProvider provider = new AnthropicModelProvider(connection, properties);
            AgentModelProviderRegistry registry = new AgentModelProviderRegistry(List.of(provider), "anthropic");
            AgentSessionFactory factory = new AgentSessionFactory(
                mateJpa, mateLocks, eventJpa, eventSpecJpa, json, transactionManager,
                new AgentToolRegistry(List.of()), registry);

            String sessionId = "test-provider-anthropic";
            AgentSession session = factory.create(sessionId, TEST_WORKSPACE, ModelSelection.empty(), "多 Provider 测试");
            List<SessionStreamEvent> received = new CopyOnWriteArrayList<>();
            Disposable sub = session.stream().subscribe(received::add);
            try {
                session.send("hi");
                assertTrue(await(() -> received.stream().anyMatch(e -> e instanceof SessionStreamEvent.TurnEnd end
                    && SessionStreamEvent.TurnEnd.COMPLETED.equals(end.status()))));
                assertTrue(received.stream().anyMatch(e -> e instanceof SessionStreamEvent.Assistant assistant
                    && assistant.message().getText() != null && assistant.message().getText().contains("ok")));
                SessionMetadata metadata = mateJpa.findById(sessionId).orElseThrow();
                assertTrue(metadata.getMetadata().contains("anthropic"));
                assertTrue(metadata.getMetadata().contains("claude-haiku-4-5"));
            } finally {
                sub.dispose();
            }
        }
    }

    @Test
    void concurrentSaveIfAbsentOnlyOneWins() throws Exception {
        SessionRepositoryAdapter adapter = newAdapter();
        String sessionId = "conc-save-if-absent";
        List<Boolean> results = runConcurrently(16, () -> adapter.saveIfAbsent(
            org.springframework.ai.session.Session.builder().id(sessionId).createdAt(Instant.now()).build()));
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(15, results.stream().filter(r -> !r).count());
        assertNotNull(adapter.findById(sessionId));
    }

    @Test
    void concurrentAppendEventAssignsUniqueSeqAndIdempotentRetryKeepsVersion() throws Exception {
        SessionRepositoryAdapter adapter = newAdapter();
        String sessionId = "conc-append";
        assertTrue(adapter.saveIfAbsent(org.springframework.ai.session.Session.builder()
            .id(sessionId).createdAt(Instant.now()).build()));

        java.util.concurrent.atomic.AtomicInteger indexSeq = new java.util.concurrent.atomic.AtomicInteger();
        List<Boolean> appended = runConcurrently(32, () -> {
            int index = indexSeq.getAndIncrement();
            adapter.appendEvent(SessionEvent.builder().id("conc-evt-" + index)
                .sessionId(sessionId).message(new UserMessage("m-" + index)).build());
            return true;
        });
        assertEquals(32, appended.size());
        assertEquals(32L, adapter.getEventVersion(sessionId));
        assertEquals(32, adapter.findEvents(sessionId, EventFilter.all()).size());
        List<Long> seqs = adapter.findRows(sessionId).stream().map(StoredSessionEvent::getSeq).sorted().toList();
        assertEquals(java.util.stream.LongStream.rangeClosed(1, 32).boxed().toList(), seqs);

        runConcurrently(16, () -> {
            adapter.appendEvent(SessionEvent.builder().id("conc-evt-0")
                .sessionId(sessionId).message(new UserMessage("retry")).build());
            return true;
        });
        assertEquals(32L, adapter.getEventVersion(sessionId));
        assertEquals(32, adapter.findEvents(sessionId, EventFilter.all()).size());

        String otherId = "conc-other-session";
        adapter.saveIfAbsent(org.springframework.ai.session.Session.builder()
            .id(otherId).createdAt(Instant.now()).build());
        assertThrows(IllegalStateException.class, () -> adapter.appendEvent(SessionEvent.builder()
            .id("conc-evt-0").sessionId(otherId).message(new UserMessage("cross")).build()));
    }

    @Test
    void concurrentAppendEventsCasAllowsSingleWinner() throws Exception {
        SessionRepositoryAdapter adapter = newAdapter();
        String sessionId = "conc-cas";
        adapter.saveIfAbsent(org.springframework.ai.session.Session.builder()
            .id(sessionId).createdAt(Instant.now()).build());
        adapter.appendEvent(SessionEvent.builder().id("cas-init")
            .sessionId(sessionId).message(new UserMessage("init")).build());
        long expected = adapter.getEventVersion(sessionId);

        java.util.concurrent.atomic.AtomicInteger indexSeq = new java.util.concurrent.atomic.AtomicInteger();
        List<Boolean> results = runConcurrently(16, () -> {
            int index = indexSeq.getAndIncrement();
            return adapter.appendEvents(sessionId, List.of(SessionEvent.builder()
                .id("cas-batch-" + index).sessionId(sessionId)
                .message(new UserMessage("batch-" + index)).build()), expected);
        });
        assertEquals(1, results.stream().filter(Boolean::booleanValue).count());
        assertEquals(expected + 1, adapter.getEventVersion(sessionId));
        assertEquals(2, adapter.findEvents(sessionId, EventFilter.all()).size());
    }

    @Test
    void concurrentSaveMetadataAndAppendEventDoNotLoseVersion() throws Exception {
        SessionRepositoryAdapter adapter = newAdapter();
        String sessionId = "conc-meta-version";
        org.springframework.ai.session.Session session = org.springframework.ai.session.Session.builder()
            .id(sessionId).createdAt(Instant.now()).metadata(Map.of("v", 0)).build();
        adapter.saveIfAbsent(session);

        List<Thread> threads = new java.util.ArrayList<>();
        for (int i = 1; i <= 20; i++) {
            final int version = i;
            threads.add(Thread.startVirtualThread(() -> adapter.appendEvent(
                SessionEvent.builder().sessionId(sessionId).message(new UserMessage("m-" + version)).build())));
            threads.add(Thread.startVirtualThread(() -> adapter.save(org.springframework.ai.session.Session.builder()
                .id(sessionId).createdAt(Instant.now()).metadata(Map.of("v", version)).build())));
        }
        for (Thread thread : threads) {
            thread.join();
        }
        assertEquals(20L, adapter.getEventVersion(sessionId));
        assertEquals(20, adapter.findEvents(sessionId, EventFilter.all()).size());
        org.springframework.ai.session.Session stored = adapter.findById(sessionId);
        assertTrue(stored.metadata().containsKey("v"));
    }

    private static <T> List<T> runConcurrently(int count, java.util.function.Supplier<T> action) throws Exception {
        java.util.concurrent.CountDownLatch ready = new java.util.concurrent.CountDownLatch(count);
        java.util.concurrent.CountDownLatch start = new java.util.concurrent.CountDownLatch(1);
        List<java.util.concurrent.Future<T>> futures = new java.util.ArrayList<>();
        try (java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < count; i++) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return action.get();
                }));
            }
            assertTrue(ready.await(5, java.util.concurrent.TimeUnit.SECONDS));
            start.countDown();
            List<T> results = new java.util.ArrayList<>();
            for (java.util.concurrent.Future<T> future : futures) {
                results.add(future.get(15, java.util.concurrent.TimeUnit.SECONDS));
            }
            return results;
        }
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

    private static String loadResource(String name) throws IOException {
        try (InputStream in = SessionRepositoryAdapterTest.class.getResourceAsStream("/replay/" + name)) {
            assertNotNull(in, "missing resource " + name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
