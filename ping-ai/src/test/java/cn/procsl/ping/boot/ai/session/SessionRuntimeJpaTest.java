package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.AgentApplication;
import cn.procsl.ping.boot.ai.session.command.Approval;
import cn.procsl.ping.boot.ai.session.command.Delivery;
import cn.procsl.ping.boot.ai.session.command.Message;
import cn.procsl.ping.boot.ai.session.command.Command;
import cn.procsl.ping.boot.ai.session.command.SessionSpec;
import cn.procsl.ping.boot.ai.session.command.ToolDecision;
import cn.procsl.ping.boot.ai.session.output.Cursor;
import cn.procsl.ping.boot.ai.session.output.PendingApproval;
import cn.procsl.ping.boot.ai.session.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.session.output.SessionState;
import cn.procsl.ping.boot.ai.session.output.SubmissionAck;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnEventTypes;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.session.EventFilter;
import org.springframework.ai.session.EventType;
import org.springframework.ai.session.SessionService;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(
    classes = {AgentApplication.class, SessionRuntimeJpaTest.ModelConfig.class},
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "spring.datasource.url=jdbc:h2:mem:session-jpa-test;DB_CLOSE_DELAY=-1",
        "spring.jpa.hibernate.ddl-auto=create-drop",
        "ping.npm.skip=true"
    }
)
@DisplayName("SessionRuntime 官方 JPA 会话存储集成测试")
class SessionRuntimeJpaTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(15);

    @org.springframework.beans.factory.annotation.Autowired
    private SessionRuntime runtime;

    @org.springframework.beans.factory.annotation.Autowired
    private JpaScriptedModel model;

    @org.springframework.beans.factory.annotation.Autowired
    private SessionService sessions;

    @org.springframework.beans.factory.annotation.Autowired
    private TurnService turns;

    @Test
    @DisplayName("审批通过官方 TurnService/SessionService 落库，TimelineEvent 仅从官方事件投影")
    void approvalPersistsThroughOfficialJpaEvents() {
        model.then(toolCall("jpa-call-1", "shell", "{\"command\":\"echo v2-jpa-ok\"}"))
            .then(text("已执行完成"));

        SessionSnapshot created = runtime.create(SessionSpec.of("JPA审批"));
        SubmissionAck ack = runtime.submit(created.sessionId(), Command.message(Message.of("跑个命令")));
        await(created.sessionId(), ack.turnId(), "PARKED");

        SessionSnapshot parked = runtime.snapshot(created.sessionId());
        assertEquals(SessionState.PARKED, parked.state().type());
        PendingApproval pending = parked.state().get(SessionState.PENDING_APPROVAL).orElseThrow();
        assertFalse(pending.calls().isEmpty());

        SubmissionAck resume = runtime.submit(created.sessionId(), Command.approval(
            new Approval(pending.questionId(), pending.calls().stream()
                .map(call -> ToolDecision.allow(call.key())).toList())));
        await(created.sessionId(), resume.turnId(), "END_TURN");

        List<org.springframework.ai.session.SessionEvent> events = sessions.getEvents(created.sessionId(), EventFilter.all());
        assertTrue(events.stream().anyMatch(e -> TurnEventTypes.QUESTION.equals(e.getType())));
        assertTrue(events.stream().anyMatch(e -> TurnEventTypes.ANSWER.equals(e.getType())));
        assertEquals(SessionState.IDLE, runtime.snapshot(created.sessionId()).state().type());

        var timeline = runtime.history(created.sessionId(), Cursor.forward(null), 100).items();
        assertTrue(timeline.stream().anyMatch(item -> TimelineEvent.APPROVAL_REQUESTED.equals(item.type())));
        assertTrue(timeline.stream().anyMatch(item -> TimelineEvent.APPROVAL_DECIDED.equals(item.type())));
        assertTrue(timeline.stream().anyMatch(item -> TimelineEvent.TOOL_MESSAGE.equals(item.type())));
    }

    @Test
    @DisplayName("内部队列状态写入官方扩展 SessionEvent 并可从数据库日志恢复")
    void queueStateUsesOfficialSessionEventStorage() throws Exception {
        model.then(Flux.concat(Flux.just(text("先")), reactor.core.publisher.Mono.delay(Duration.ofMillis(300))
            .thenMany(Flux.just(text("完成"))))).then(text("队列第二答"));

        SessionSnapshot created = runtime.create(SessionSpec.of("JPA队列"));
        SubmissionAck first = runtime.submit(created.sessionId(), Command.message(Message.of("第一条")));
        long deadline = System.nanoTime() + TIMEOUT.toNanos();
        while (!turns.status(created.sessionId()).isRunning() && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        SubmissionAck queued = runtime.submit(created.sessionId(), Command.message(
            new Message("第二条", List.of(), Delivery.QUEUE, "jpa-input-2", List.of())));
        assertEquals(SubmissionAck.ENQUEUED, queued.type());

        assertTrue(sessions.getEvents(created.sessionId(), EventFilter.all()).stream()
            .anyMatch(e -> e.getType().equals(EventType.of("AI.V2.INBOX"))));

        await(created.sessionId(), first.turnId(), "END_TURN");
        long drainDeadline = System.nanoTime() + TIMEOUT.toNanos();
        while (System.nanoTime() < drainDeadline) {
            boolean drained = runtime.snapshot(created.sessionId()).state().get(SessionState.QUEUE)
                .orElseThrow().items().isEmpty();
            boolean answered = sessions.getActiveMessages(created.sessionId()).stream()
                .anyMatch(m -> "队列第二答".equals(m.getText()));
            if (drained && answered) break;
            Thread.sleep(40);
        }
        assertEquals(List.of("第一条", "第二条"), sessions.getActiveMessages(created.sessionId()).stream()
            .filter(m -> "user".equals(m.getMessageType().getValue())).map(m -> m.getText()).toList());
        assertEquals(0, runtime.history(created.sessionId(), Cursor.forward(null), 100).items().stream()
            .filter(item -> item.type().equals("AI.V2.INBOX")).count());
    }

    private TimelineEvent.StatusBody await(String sessionId, String turnId, String expected) {
        TimelineEvent.StatusBody body = runtime.stream(sessionId)
            .filter(e -> TimelineEvent.STATUS.equals(e.type()))
            .map(e -> (TimelineEvent.StatusBody) e.body())
            .filter(item -> turnId.equals(item.runId()) && !SessionState.RUNNING.equals(item.status()))
            .filter(item -> "PARKED".equals(expected) ? SessionState.PARKED.equals(item.status())
                : expected.equals(item.stopReason()))
            .next().block(TIMEOUT);
        assertNotNull(body, "等待事件超时: " + expected);
        return body;
    }

    private static ChatResponse text(String value) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(value))));
    }

    private static ChatResponse toolCall(String id, String name, String args) {
        AssistantMessage message = AssistantMessage.builder().content("")
            .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, args))).build();
        return new ChatResponse(List.of(new Generation(message)));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ModelConfig {
        @Bean
        @Primary
        JpaScriptedModel jpaScriptedModel() {
            return new JpaScriptedModel();
        }
    }

    public static class JpaScriptedModel implements ChatModel {
        private final ConcurrentLinkedQueue<Flux<ChatResponse>> scripts = new ConcurrentLinkedQueue<>();

        JpaScriptedModel then(ChatResponse... responses) {
            scripts.add(Flux.fromArray(responses));
            return this;
        }

        JpaScriptedModel then(Flux<ChatResponse> flux) {
            scripts.add(flux);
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
            Flux<ChatResponse> next = scripts.poll();
            return next != null ? next : Flux.error(new IllegalStateException("脚本已耗尽"));
        }
    }
}
