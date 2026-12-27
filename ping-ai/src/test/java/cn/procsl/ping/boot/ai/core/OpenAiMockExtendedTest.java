package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;
import cn.procsl.ping.boot.ai.session.SessionManager.PendingApproval;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.common.ServiceException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.StopReason;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("OpenAI Mock 完整补充场景")
class OpenAiMockExtendedTest {
    private SessionRepository repository;


    private static final Duration TIMEOUT = Duration.ofSeconds(40);
    private static final String SESSION_ID = "1";

    private SessionService sessions;
    private TurnService turns;
    private ToolCallingManager approvalTools;
    private ToolCallingManager selectiveApprovalTools;

    @BeforeEach
    void setUp() {
        this.repository = InMemorySessionRepository.builder().build();
        repository.save(Session.builder()
            .id(SESSION_ID)
            .metadata(Map.of("agent", "true"))
            .build());
        sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        turns = new TurnService(sessions);
        approvalTools = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) -> true)
            .maxTotalToolCalls(10)
            .build();
        selectiveApprovalTools = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) ->
                "sampleTool".equals(toolCall.name()))
            .maxTotalToolCalls(10)
            .build();
    }

    @Test
    @DisplayName("【错误码】上下文超长 context_length_exceeded 映射为错误且不产生完成事件")
    void contextLengthExceededMapsToError() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, MockLlmProvider.sondahub("[[error:context]]"));

        assertErrorEvents(events);
        assertEquals(StopReason.ERROR, turns.status(SESSION_ID).stopReason());
        assertTrue(agent.messages(SESSION_ID, SessionManager.MessageScope.HISTORY).stream().anyMatch(item -> "error".equals(item.type())));
    }

    @Test
    @DisplayName("【错误码】配额不足 insufficient_quota 映射为错误事件")
    void insufficientQuotaMapsToError() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, MockLlmProvider.sondahub("[[error:quota]]"));

        assertErrorEvents(events);
    }

    @Test
    @DisplayName("【错误码】401 鉴权失败与 llm-mock 指定状态码优先返回鉴权错误")
    void authenticationErrorTakesPrecedence() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager sondahub = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));
        List<StreamEvent> events = chat(sondahub, MockLlmProvider.sondahub("[[error:401]]"));
        assertErrorEvents(events);

        MockLlmProvider.LLM_MOCK.assumeAvailable();
        SessionManager llmMock = agent(MockLlmProvider.LLM_MOCK.chatModel("gpt-4o", TIMEOUT,
            Map.of("x-llm-mock-status", "401")));
        List<StreamEvent> headerEvents = chat(llmMock, "hello");
        assertErrorEvents(headerEvents);
        String message = String.valueOf(errorEvent(headerEvents).payload().get("message"));
        assertTrue(message.contains("401") || message.toLowerCase().contains("api key")
                || message.toLowerCase().contains("auth") || message.toLowerCase().contains("key"),
            () -> "鉴权错误信息不明确: " + message);
    }

    @Test
    @DisplayName("【错误码】FunAPI 429 与 500 场景均映射为错误事件且回合状态归位")
    void funapiRateLimitAndServerErrors() {
        MockLlmProvider.FUNAPI.assumeAvailable();
        for (String model : List.of("mock-429", "mock-500")) {
            SessionManager agent = agent(MockLlmProvider.FUNAPI.chatModel(model, TIMEOUT));
            List<StreamEvent> events = chat(agent, "hello");
            assertErrorEvents(events);
        }
    }

    @Test
    @DisplayName("【会话韧性】429 失败回合结束后同一会话可立即继续正常对话")
    void recoversConversationAfterRateLimit() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> failed = chat(agent, MockLlmProvider.sondahub("[[error:429]]"));
        assertErrorEvents(failed);

        List<StreamEvent> recovered = chat(agent, "Say this is a test");
        assertTrue(recovered.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertTrue(textOf(recovered).contains("This is a test"), () -> "恢复后回复异常: " + textOf(recovered));
        assertEquals(StopReason.END_TURN, turns.status(SESSION_ID).stopReason());

        List<Message> active = sessions.getActiveMessages(SESSION_ID);
        assertTrue(hasOrphanToolCalls(active) == false, "会话消息不应存在无结果的工具调用");
        assertTrue(active.stream().anyMatch(m -> m.getMessageType() == MessageType.USER
            && m.getText().contains("[[error:429]]")));
        assertTrue(active.stream().anyMatch(m -> m.getMessageType() == MessageType.USER
            && m.getText().contains("Say this is a test")));
    }

    @Test
    @DisplayName("【流与内容】FunAPI mock-stream-cut 无完成标记提前 EOF 判为错误并保存中断部分回复")
    void streamCutWithoutDoneMarkerReportsErrorAndKeepsPartialReply() {
        MockLlmProvider.FUNAPI.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.FUNAPI.chatModel("mock-stream-cut", TIMEOUT));

        List<StreamEvent> events = chat(agent, "hello");

        assertErrorEvents(events);
        assertEquals(StopReason.ERROR, turns.status(SESSION_ID).stopReason());
        assertFalse(textOf(events).isBlank(), "截断前已输出的部分文本应正常下发给前端");
        List<Message> assistants = sessions.getActiveMessages(SESSION_ID).stream()
            .filter(m -> m.getMessageType() == MessageType.ASSISTANT).toList();
        assertFalse(assistants.isEmpty(), "部分回复应落库");
        assertEquals(Boolean.TRUE,
            assistants.get(assistants.size() - 1).getMetadata().get(cn.procsl.ping.boot.ai.common.SessionMetadata.INTERRUPTED),
            "截断保存的残句必须标记为中断回复而非完整回复");
    }

    @Test
    @DisplayName("【流与内容】慢首字节 mock-slow 触发客户端超时且耗时受限")
    void slowFirstByteTimesOutWithinClientTimeout() {
        MockLlmProvider.FUNAPI.assumeAvailable();
        SessionManager agent = agent(
            MockLlmProvider.FUNAPI.chatModel("mock-slow", Duration.ofSeconds(3)));

        long start = System.nanoTime();
        List<StreamEvent> events = chat(agent, "hello");
        long elapsedMs = Duration.ofNanos(System.nanoTime() - start).toMillis();

        assertErrorEvents(events);
        assertTrue(elapsedMs < 7500, () -> "未在超时窗口内中断, 耗时 " + elapsedMs + "ms");
    }

    @Test
    @DisplayName("【流与内容】取消运行中的慢流立即释放回合并允许继续提问")
    void cancelInFlightSlowStreamReleasesSession() throws Exception {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(
            MockLlmProvider.SONDAHUB.chatModel("gpt-4o", Duration.ofSeconds(20)));

        CompletableFuture<List<StreamEvent>> running = CompletableFuture.supplyAsync(() ->
            agent.send(SESSION_ID, SessionManager.SendCommand.direct(MockLlmProvider.sondahub("[[slow]]")))
                .collectList().block(TIMEOUT));

        awaitCondition(() -> turns.status(SESSION_ID).isRunning(), Duration.ofSeconds(5));
        Thread.sleep(1200);
        long cancelAt = System.nanoTime();
        agent.update(SESSION_ID, SessionManager.UpdateCommand.cancelAction());

        List<StreamEvent> cancelledEvents = running.get(8, TimeUnit.SECONDS);
        assertNotNull(cancelledEvents);
        long elapsedMs = Duration.ofNanos(System.nanoTime() - cancelAt).toMillis();
        assertTrue(elapsedMs < 8000, "取消后流未及时结束");

        awaitCondition(() -> !turns.status(SESSION_ID).isRunning(), Duration.ofSeconds(5));
        assertEquals(StopReason.STOPPED, turns.status(SESSION_ID).stopReason());

        List<StreamEvent> next = chat(agent, "Say this is a test");
        assertTrue(next.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertEquals(StopReason.END_TURN, turns.status(SESSION_ID).stopReason());
    }

    @Test
    @DisplayName("【流与内容】长输出 tokens 流式拼接文本与落库助手消息完全一致")
    void longTokenStreamTextMatchesPersistedMessage() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> events = chat(agent, "[[tokens:400]] 请用一句话回答。");

        assertFalse(events.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())),
            () -> "长流出现错误: " + errorEvent(events));
        assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        String streamed = textOf(events);
        assertFalse(streamed.isBlank(), "长流文本为空");
        List<Message> messages = sessions.getActiveMessages(SESSION_ID);
        Message lastAssistant = messages.stream()
            .filter(m -> m.getMessageType() == MessageType.ASSISTANT)
            .reduce((a, b) -> b).orElseThrow();
        assertEquals(streamed, lastAssistant.getText());
    }

    @Test
    @DisplayName("【工具闭环】审批批准后真实执行工具并把结果回传模型生成最终答复")
    void approveToolExecutesAndFeedsResultBackToModel() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));

        List<StreamEvent> paused = chat(agent, MockLlmProvider.sondahub("[[tool]]"));
        String questionId = (String) approvalEvent(paused).payload().get("question_id");

        List<StreamEvent> resumed = decideAll(agent, questionId, true, null);

        assertTrue(resumed.stream().anyMatch(e -> EventMapper.TOOL_RESULT.equals(e.type())
            && Boolean.FALSE.equals(e.payload().get("is_error"))));
        assertFalse(resumed.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())));
        assertTrue(resumed.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertEquals(StopReason.END_TURN, turns.status(SESSION_ID).stopReason());
        assertTrue(textOf(resumed).contains("ok"),
            () -> "模型最终答复未包含工具结果 ok: " + textOf(resumed));
        assertFalse(hasOrphanToolCalls(sessions.getActiveMessages(SESSION_ID)));
    }

    @Test
    @DisplayName("【工具闭环】tools:all 并行多个工具全部批准后每个调用都有对应结果")
    void parallelToolsAllApprovedAllExecuted() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT),
            List.of(TestToolProvider.provider(), weatherTools()), approvalTools);

        List<StreamEvent> paused = chat(agent, MockLlmProvider.sondahub("[[tools:all]]"));
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> calls = (List<Map<String, Object>>) approvalEvent(paused).payload().get("tool_calls");
        assertNotNull(calls);
        assertTrue(calls.size() >= 2, () -> "期望并行工具调用 >=2, 实际: " + calls);

        String questionId = (String) approvalEvent(paused).payload().get("question_id");
        List<StreamEvent> resumed = decideAll(agent, questionId, true, null);

        assertFalse(resumed.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())),
            () -> "并行工具恢复出错: " + errorEvent(resumed));
        assertTrue(resumed.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertEquals(StopReason.END_TURN, turns.status(SESSION_ID).stopReason());

        long toolResultCount = sessions.getActiveMessages(SESSION_ID).stream()
            .filter(ToolResponseMessage.class::isInstance)
            .flatMap(m -> ((ToolResponseMessage) m).getResponses().stream())
            .count();
        assertEquals(calls.size(), toolResultCount, "落库的 tool 结果数应与 tool_calls 数一致");
        assertFalse(hasOrphanToolCalls(sessions.getActiveMessages(SESSION_ID)));
    }

    @Test
    @DisplayName("【工具闭环】并行工具部分批准部分拒绝时结果完整且后续模型请求不报 400")
    void parallelToolsPartialDenyKeepsToolProtocolIntact() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT),
            List.of(TestToolProvider.provider(), weatherTools()), approvalTools);

        List<StreamEvent> paused = chat(agent, MockLlmProvider.sondahub("[[tools:all]]"));
        StreamEvent approval = approvalEvent(paused);
        String questionId = (String) approval.payload().get("question_id");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> calls = (List<Map<String, Object>>) approval.payload().get("tool_calls");
        assertTrue(calls.size() >= 2);

        List<ToolDecision> decisions = new java.util.ArrayList<>();
        for (int i = 0; i < calls.size(); i++) {
            boolean approve = i == 0;
            decisions.add(new ToolDecision(
                String.valueOf(calls.get(i).get("key")), approve, approve ? null : "用户拒绝此项"));
        }
        List<StreamEvent> resumed = agent.send(SESSION_ID, SessionManager.SendCommand.approve(questionId, decisions))
            .collectList().block(TIMEOUT);

        assertNotNull(resumed);
        assertFalse(resumed.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())),
            () -> "部分拒绝后模型请求失败: " + errorEvent(resumed));
        assertTrue(resumed.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        List<ToolResponseMessage> toolMessages = sessions.getActiveMessages(SESSION_ID).stream()
            .filter(ToolResponseMessage.class::isInstance).map(ToolResponseMessage.class::cast).toList();
        List<String> allResponses = toolMessages.stream()
            .flatMap(m -> m.getResponses().stream())
            .map(org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse::responseData)
            .toList();
        assertEquals(calls.size(), allResponses.size());
        assertTrue(allResponses.stream().anyMatch(r -> r.contains("用户拒绝此项")));
        assertFalse(hasOrphanToolCalls(sessions.getActiveMessages(SESSION_ID)));
    }

    @Test
    @DisplayName("【工具闭环】FunAPI mock-tool-call 审批批准后模型引用工具结果作答")
    void funapiToolCallModelConsumesToolResult() {
        MockLlmProvider.FUNAPI.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.FUNAPI.chatModel("mock-tool-call", TIMEOUT));

        List<StreamEvent> paused = chat(agent, "查天气");
        StreamEvent approval = approvalEvent(paused);
        String questionId = (String) approval.payload().get("question_id");

        List<StreamEvent> resumed = decideAll(agent, questionId, true, null);

        assertTrue(resumed.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertEquals("The tool returned: \"ok\"", textOf(resumed).trim(),
            () -> "FunAPI 未正确引用工具结果: " + textOf(resumed));
    }

    @Test
    @DisplayName("【工具闭环】llm-mock 自定义工具调用请求头透传中文 JSON 参数并正确执行")
    void customToolCallHeaderBindsChineseArguments() throws Exception {
        MockLlmProvider.LLM_MOCK.assumeAvailable();
        String esc = "\\" + "u";
        String innerArgs = "{\"city\":\"" + esc + "676d" + esc + "5dde\"}";
        String toolCallsJson = "[{\"name\":\"weatherLookup\",\"arguments\":\""
            + innerArgs.replace("\\", "\\\\").replace("\"", "\\\"") + "\"}]";
        ToolCallingManager boundedTools = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((toolCall, toolMetadata) -> false)
            .maxTotalToolCalls(2)
            .build();
        SessionManager agent = agent(MockLlmProvider.LLM_MOCK.chatModel("gpt-4o", TIMEOUT,
            Map.of("x-llm-mock-tool-calls", toolCallsJson)),
            List.of(weatherTools()), boundedTools);

        List<StreamEvent> first = chat(agent, "查杭州天气");
        assertFalse(first.stream().anyMatch(e -> EventMapper.APPROVAL_REQUIRED.equals(e.type())),
            () -> "非审批工具不应进入审批: " + first);
        List<String> toolOutputs = sessions.getActiveMessages(SESSION_ID).stream()
            .filter(ToolResponseMessage.class::isInstance)
            .flatMap(m -> ((ToolResponseMessage) m).getResponses().stream())
            .map(org.springframework.ai.chat.messages.ToolResponseMessage.ToolResponse::responseData)
            .toList();
        assertFalse(toolOutputs.isEmpty());
        assertEquals("天气晴朗:杭州", toolOutputs.get(0), () -> "首条工具结果未绑定中文参数: " + toolOutputs);
        assertFalse(hasOrphanToolCalls(sessions.getActiveMessages(SESSION_ID)));
    }

    @Test
    @DisplayName("【工具闭环】审批非法问题 ID、重复审批与等待审批时取消均抛 409 业务异常")
    void rejectsInvalidApprovalOperationsWith409() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));
        List<StreamEvent> paused = chat(agent, MockLlmProvider.sondahub("[[tool]]"));
        String questionId = (String) approvalEvent(paused).payload().get("question_id");

        ServiceException wrongId = assertThrows(ServiceException.class, () -> agent.send(SESSION_ID, SessionManager.SendCommand.approve("wrong-question-id", List.of(new ToolDecision("any", false, "x")))));
        assertEquals(409, wrongId.getStatusCode());
        assertEquals("APPROVAL_EXPIRED", wrongId.getCode());

        ServiceException cancelParked = assertThrows(ServiceException.class,
            () -> agent.update(SESSION_ID, SessionManager.UpdateCommand.cancelAction()));
        assertEquals(409, cancelParked.getStatusCode());
        assertEquals("APPROVAL_PENDING", cancelParked.getCode());

        decideAll(agent, questionId, false, "结束审批");
        ServiceException afterDone = assertThrows(ServiceException.class, () -> agent.send(SESSION_ID, SessionManager.SendCommand.approve(questionId, List.of(new ToolDecision("any", false, "x")))));
        assertEquals(409, afterDone.getStatusCode());
    }

    @Test
    @DisplayName("【重试】关闭重试时 flaky 503 直接失败")
    void flakyErrorFailsWhenRetriesDisabled() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(
            MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT, Map.of(), 0));

        List<StreamEvent> events = chat(agent, "[[flaky:503]] 请用一句话回答。");

        assertErrorEvents(events);
    }

    @Test
    @DisplayName("【重试】开启重试后 flaky 503 首次失败自动重试并成功完成回合")
    void flakyErrorRecoversWhenRetriesEnabled() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(
            MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT, Map.of(), 2));

        List<StreamEvent> events = chat(agent, "[[flaky:503]] 请用一句话回答。");

        assertFalse(events.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())),
            () -> "开启重试后 flaky 请求不应失败: " + errorEvent(events));
        assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertFalse(textOf(events).isBlank());
        assertEquals(StopReason.END_TURN, turns.status(SESSION_ID).stopReason());
    }

    @Test
    @DisplayName("【内容与编码】llm-mock base64 响应优先且完整解码中文换行与 Emoji")
    void base64ResponseDecodesUtf8AndOverridesAscii() {
        MockLlmProvider.LLM_MOCK.assumeAvailable();
        String expected = "你好，世界！第二行 🎉 \"quoted\"";
        String encoded = Base64.getEncoder().encodeToString(expected.getBytes(StandardCharsets.UTF_8));
        SessionManager agent = agent(MockLlmProvider.LLM_MOCK.chatModel("gpt-4o", TIMEOUT,
            Map.of("x-llm-mock-response", "ASCII fallback",
                "x-llm-mock-response-base64", encoded)));

        List<StreamEvent> events = chat(agent, "hello");

        assertFalse(events.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())));
        assertEquals(expected, textOf(events));
        assertEquals(expected, sessions.getActiveMessages(SESSION_ID).stream()
            .filter(m -> m.getMessageType() == MessageType.ASSISTANT)
            .reduce((a, b) -> b).orElseThrow().getText());
    }

    @Test
    @DisplayName("【内容与编码】FunAPI mock-json 返回可解析的 JSON 文本")
    void funapiJsonResponseIsValidJson() throws Exception {
        MockLlmProvider.FUNAPI.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.FUNAPI.chatModel("mock-json", TIMEOUT));

        List<StreamEvent> events = chat(agent, "给我一个 JSON");

        assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        String text = textOf(events).trim();
        assertFalse(text.isEmpty());
        assertNotNull(tools.jackson.databind.json.JsonMapper.builder().build().readTree(text));
    }

    @Test
    @DisplayName("【队列与引导】运行中入队的消息在当前回合结束后由后台泵独立执行完成")
    void queuedFollowUpRunsAfterCurrentTurn() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT));
        var session = agent.create(SessionManager.CreateCommand.of("队列测试"));
        String sid = session.id();

        reactor.core.Disposable first = agent.send(sid, SessionManager.SendCommand.direct("[[slow]] 请用一句话回答。")).subscribe();
        try {
            awaitCondition(() -> "RUNNING".equals(agent.get(sid, SessionManager.Projection.RUNTIME).status()), Duration.ofSeconds(5));
            TestSessionManagers.enqueue(agent, sid, "Say this is a test", "queue", false);
            assertEquals(1, agent.messages(sid, SessionManager.MessageScope.PENDING).size());

            awaitCondition(() -> agent.messages(sid, SessionManager.MessageScope.PENDING).isEmpty()
                && !turns.status(sid).isRunning(), TIMEOUT);
            awaitCondition(() -> sessions.getActiveMessages(sid).stream()
                .anyMatch(m -> m.getMessageType() == MessageType.ASSISTANT
                    && m.getText() != null && m.getText().contains("This is a test")), TIMEOUT);

            List<String> users = sessions.getActiveMessages(sid).stream()
                .filter(UserMessage.class::isInstance).map(Message::getText).toList();
            assertEquals(2, users.size());
            assertTrue(users.get(0).contains("[[slow]]"));
            assertEquals("Say this is a test", users.get(1));
        } finally {
            first.dispose();
        }
    }

    @Test
    @DisplayName("【队列与引导】工具执行期间提交的引导在下一模型边界注入且历史中仅落库一次")
    void steerInjectedAtNextModelBoundaryOverHttp() {
        MockLlmProvider.SONDAHUB.assumeAvailable();
        AtomicReference<SessionManager> agentRef = new AtomicReference<>();
        HookTools hooks = new HookTools();
        ToolCallbackProvider hookProvider = ToolCallbackProvider.from(ToolCallbacks.from(hooks));
        hooks.beforeReturn = () -> {
            SessionManager current = agentRef.get();
            TestSessionManagers.enqueue(current, SESSION_ID, "STEER_EXTRA_INSTRUCTION", "steer", false);
        };

        SessionManager agent = agent(MockLlmProvider.SONDAHUB.chatModel("gpt-4o", TIMEOUT),
            List.of(hookProvider), selectiveApprovalTools);
        agentRef.set(agent);

        List<StreamEvent> events = chat(agent, "[[tool:fastHookTool]]");

        assertFalse(events.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())),
            () -> "steer 注入后回合报错: " + errorEvent(events));
        assertTrue(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())));
        assertTrue(agent.messages(SESSION_ID, SessionManager.MessageScope.PENDING).isEmpty(), "注入后收件箱应清空");

        List<Message> active = sessions.getActiveMessages(SESSION_ID);
        long steerCount = active.stream().filter(m -> m.getMessageType() == MessageType.USER
            && "STEER_EXTRA_INSTRUCTION".equals(m.getText())).count();
        assertEquals(1, steerCount, "steer 消息应恰好落库一次");
        int lastToolIndex = -1;
        int steerIndex = -1;
        for (int i = 0; i < active.size(); i++) {
            if (active.get(i).getMessageType() == MessageType.TOOL) {
                lastToolIndex = i;
            }
            if ("STEER_EXTRA_INSTRUCTION".equals(active.get(i).getText())) {
                steerIndex = i;
            }
        }
        assertTrue(steerIndex > lastToolIndex && lastToolIndex >= 0,
            "steer 用户消息必须位于工具结果之后, steer=" + steerIndex + ", lastTool=" + lastToolIndex);
        assertEquals(StopReason.END_TURN, turns.status(SESSION_ID).stopReason());
    }

    private SessionManager agent(ChatModel model) {
        return agent(model, List.of(TestToolProvider.provider()), approvalTools);
    }

    private SessionManager agent(ChatModel model, List<ToolCallbackProvider> providers,
                                 ToolCallingManager manager) {
        return TestSessionManagers.create(model, sessions, repository, turns, manager, providers);
    }

    private List<StreamEvent> chat(SessionManager agent, String text) {
        return agent.send(SESSION_ID, SessionManager.SendCommand.direct(text)).collectList().block(TIMEOUT);
    }

    private String textOf(List<StreamEvent> events) {
        StringBuilder sb = new StringBuilder();
        for (StreamEvent event : events) {
            if (EventMapper.TEXT_DELTA.equals(event.type()) && event.payload().get("text") != null) {
                sb.append(event.payload().get("text"));
            }
        }
        return sb.toString();
    }

    private StreamEvent errorEvent(List<StreamEvent> events) {
        return events.stream().filter(e -> EventMapper.ERROR.equals(e.type()))
            .findFirst().orElse(null);
    }

    private void assertErrorEvents(List<StreamEvent> events) {
        assertNotNull(events);
        assertTrue(events.stream().anyMatch(e -> EventMapper.ERROR.equals(e.type())),
            () -> "缺少错误事件: " + events);
        assertFalse(events.stream().anyMatch(e -> EventMapper.DONE.equals(e.type())),
            () -> "错误回合不应产生完成事件: " + events);
        assertFalse(turns.status(SESSION_ID).isRunning(), "回合不应卡在运行中");
    }

    private StreamEvent approvalEvent(List<StreamEvent> events) {
        assertNotNull(events);
        assertTrue(events.stream().anyMatch(e -> EventMapper.APPROVAL_REQUIRED.equals(e.type())),
            () -> "缺少审批事件: " + events);
        return events.stream().filter(e -> EventMapper.APPROVAL_REQUIRED.equals(e.type()))
            .findFirst().orElseThrow();
    }

    private List<StreamEvent> decideAll(SessionManager agent, String questionId,
                                        boolean approved, String message) {
        SessionManager.PendingApproval pending = agent.get(SESSION_ID, SessionManager.Projection.RUNTIME).pendingApproval();
        assertNotNull(pending);
        List<ToolDecision> decisions = pending.toolCalls().stream()
            .map(call -> new ToolDecision(call.key(), approved, message))
            .toList();
        List<StreamEvent> resumed = agent.send(SESSION_ID, SessionManager.SendCommand.approve(questionId, decisions))
            .collectList().block(TIMEOUT);
        assertNotNull(resumed);
        return resumed;
    }

    private static boolean hasOrphanToolCalls(List<Message> messages) {
        java.util.Set<String> answered = new java.util.HashSet<>();
        for (Message message : messages) {
            if (message instanceof ToolResponseMessage trm) {
                trm.getResponses().forEach(r -> answered.add(r.id()));
            }
        }
        for (Message message : messages) {
            if (message.getMessageType() == MessageType.ASSISTANT
                && message instanceof org.springframework.ai.chat.messages.AssistantMessage am) {
                for (var call : am.getToolCalls()) {
                    if (!answered.contains(call.id())) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    private static void awaitCondition(BooleanSupplier condition, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError("等待被中断", e);
            }
        }
        assertTrue(condition.getAsBoolean(), "条件等待超时");
    }

    private static ToolCallbackProvider weatherTools() {
        return ToolCallbackProvider.from(ToolCallbacks.from(new WeatherTools()));
    }

    public static final class WeatherTools {

        @Tool(name = "weatherLookup", description = "查询指定城市的天气", resultConverter = PlainTextToolResultConverter.class)
        public String weatherLookup(@ToolParam(description = "城市名称") String city) {
            return "天气晴朗:" + city;
        }
    }

    public static final class HookTools {

        private volatile Runnable beforeReturn = () -> { };

        @Tool(name = "fastHookTool", description = "快速测试钩子工具")
        public String fastHookTool() {
            beforeReturn.run();
            return "hook-ok";
        }
    }
}
