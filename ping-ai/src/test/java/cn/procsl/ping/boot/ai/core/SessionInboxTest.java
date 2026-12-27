package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.stream.StreamEvent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.DefaultSessionService;
import org.springframework.ai.session.InMemorySessionRepository;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("会话收件箱排队与引导")
class SessionInboxTest {

    private static final Duration TIMEOUT = Duration.ofSeconds(25);

    @Test
    @DisplayName("运行中排队、插队与排序后，即使客户端取消订阅服务端仍逐条跑完所有回合，且重启缓存可恢复")
    void drainsQueuedMessagesOneByOneInBackground() {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        SessionService sessions = DefaultSessionService.builder()
            .sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        List<String> promptsSeen = new CopyOnWriteArrayList<>();

        ChatModel model = new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                String lastUser = prompt.getInstructions().stream()
                    .filter(UserMessage.class::isInstance)
                    .reduce((a, b) -> b).map(Message::getText).orElse("");
                promptsSeen.add(lastUser);
                long delay = "慢任务".equals(lastUser) ? 700 : 60;
                return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("回答:" + lastUser)))))
                    .delayElements(Duration.ofMillis(delay));
            }
        };
        SessionManager agent = agent(model, sessions, repository, turns, false);

        var session = agent.create(SessionManager.CreateCommand.of("队列测试"));
        String sid = session.id();
        reactor.core.Disposable clientSub = agent.send(sid, SessionManager.SendCommand.direct("慢任务")).collectList().subscribe();

        awaitCondition(() -> promptsSeen.contains("慢任务"), Duration.ofSeconds(3));
        TestSessionManagers.enqueue(agent, sid, "排队A", "queue", false);
        TestSessionManagers.enqueue(agent, sid, "排队B", "queue", false);
        TestSessionManagers.enqueue(agent, sid, "插队C", "queue", true);

        assertEquals(List.of("插队C", "排队A", "排队B"),
            agent.messages(sid, SessionManager.MessageScope.PENDING).stream().map(SessionManager.MessageView::text).toList());

        // 模拟另一个服务实例/重启后冷缓存读取
        SessionManager freshInstance = agent(model, sessions, repository, new TurnService(sessions), false);
        assertEquals(List.of("插队C", "排队A", "排队B"),
            freshInstance.messages(sid, SessionManager.MessageScope.PENDING).stream().map(SessionManager.MessageView::text).toList());

        List<SessionManager.MessageView> queued = agent.messages(sid, SessionManager.MessageScope.PENDING);
        String idA = idOf(queued, "排队A");
        String idB = idOf(queued, "排队B");
        String idC = idOf(queued, "插队C");
        TestSessionManagers.inboxAction(agent, sid, idB, "reorder", List.of(idB, idA, idC));
        assertEquals(List.of("排队B", "排队A", "插队C"),
            agent.messages(sid, SessionManager.MessageScope.PENDING).stream().map(SessionManager.MessageView::text).toList());

        // 前端本地取消消费，后端任务仍须完成并继续排空队列
        clientSub.dispose();

        awaitCondition(() -> agent.messages(sid, SessionManager.MessageScope.PENDING).isEmpty() && promptsSeen.size() >= 4, TIMEOUT);
        awaitCondition(() -> !"RUNNING".equals(agent.get(sid, SessionManager.Projection.RUNTIME).status()), Duration.ofSeconds(5));

        List<String> users = sessions.getActiveMessages(sid).stream()
            .filter(UserMessage.class::isInstance).map(Message::getText).toList();
        assertEquals(List.of("慢任务", "排队B", "排队A", "插队C"), users);
    }

    @Test
    @DisplayName("忙碌会话中排队项的移除与排序")
    void inboxActions() {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        SessionService sessions = DefaultSessionService.builder()
            .sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        List<String> started = new CopyOnWriteArrayList<>();
        ChatModel slowModel = new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                started.add("x");
                return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("ok")))))
                    .delayElements(Duration.ofMillis(800));
            }
        };
        SessionManager agent = agent(slowModel, sessions, repository, turns, false);
        String sid = agent.create(SessionManager.CreateCommand.of("操作测试")).id();
        reactor.core.Disposable sub = agent.send(sid, SessionManager.SendCommand.direct("忙碌中")).subscribe();
        awaitCondition(() -> !started.isEmpty(), Duration.ofSeconds(3));

        SessionManager.MessageView q1 = TestSessionManagers.enqueue(agent, sid, "第一条", "queue", false).stream()
            .filter(i -> i.text().equals("第一条")).findFirst().orElseThrow();
        TestSessionManagers.enqueue(agent, sid, "第二条", "queue", false);
        List<SessionManager.MessageView> afterRemove = TestSessionManagers.inboxAction(agent, sid, q1.id(), "remove", null);
        assertEquals(List.of("第二条"), afterRemove.stream().map(SessionManager.MessageView::text).toList());

        TestSessionManagers.enqueue(agent, sid, "第三条", "queue", false);
        List<SessionManager.MessageView> two = agent.messages(sid, SessionManager.MessageScope.PENDING);
        List<SessionManager.MessageView> reordered = TestSessionManagers.inboxAction(agent, sid, two.get(1).id(), "reorder", List.of(two.get(1).id(), two.get(0).id()));
        assertEquals(List.of("第三条", "第二条"), reordered.stream().map(SessionManager.MessageView::text).toList());

        sub.dispose();
        agent.update(sid, SessionManager.UpdateCommand.cancelAction());
    }

    @Test
    @DisplayName("运行中加入的引导在下一模型调用轮注入、流式推送 inbox.steered 事件且只落库一次")
    void steerInjectsAtNextModelRound() {
        SessionRepository repository = InMemorySessionRepository.builder().build();
        SessionService sessions = DefaultSessionService.builder()
            .sessionRepository(repository).build();
        TurnService turns = new TurnService(sessions);
        List<List<String>> roundUsers = new CopyOnWriteArrayList<>();
        AtomicReference<SessionManager> agentRef = new AtomicReference<>();
        AtomicReference<String> sidRef = new AtomicReference<>();

        ChatModel model = new ChatModel() {
            private final java.util.concurrent.atomic.AtomicInteger calls = new java.util.concurrent.atomic.AtomicInteger();

            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                return stream(prompt).blockFirst();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                int round = calls.getAndIncrement();
                roundUsers.add(prompt.getInstructions().stream()
                    .filter(UserMessage.class::isInstance).map(Message::getText).toList());
                if (round == 0) {
                    return Flux.defer(() -> {
                        TestSessionManagers.enqueue(agentRef.get(), sidRef.get(), "请顺便注意引导内容", "steer", false);
                        AssistantMessage.ToolCall toolCall = new AssistantMessage.ToolCall(
                            "call-steer-1", "function", "sampleTool", "{}");
                        return Flux.just(new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(toolCall)).build()))));
                    });
                }
                return Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("已根据引导完成")))));
            }
        };

        SessionManager agent = agent(model, sessions, repository, turns, false);
        agentRef.set(agent);
        String sid = agent.create(SessionManager.CreateCommand.of("steer测试")).id();
        sidRef.set(sid);

        List<StreamEvent> events = agent.send(sid, SessionManager.SendCommand.direct("原始问题")).collectList().block(TIMEOUT);
        assertTrue(events != null && events.stream().anyMatch(e -> "inbox.steered".equals(e.type())));
        assertTrue(roundUsers.size() >= 2);
        assertTrue(roundUsers.get(1).contains("请顺便注意引导内容"));
        assertEquals(0, agent.messages(sid, SessionManager.MessageScope.PENDING).size(), "steer 注入后不应继续残留在收件箱");

        long storedCount = sessions.getActiveMessages(sid).stream()
            .filter(UserMessage.class::isInstance)
            .filter(m -> "请顺便注意引导内容".equals(m.getText())).count();
        assertEquals(1, storedCount, "steer 用户消息在会话历史中只能出现一次");
    }

    private static String idOf(List<SessionManager.MessageView> items, String text) {
        return items.stream().filter(i -> text.equals(i.text())).findFirst().orElseThrow().id();
    }

    private static SessionManager agent(ChatModel model, SessionService sessions,
                                        SessionRepository repository, TurnService turns, boolean approval) {
        ToolCallingManager manager = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, metadata) -> approval)
            .maxTotalToolCalls(5)
            .build();
        ChatClientFactory factory = new ChatClientFactory(
            model, null, sessions, manager, List.of(TestToolProvider.provider()));
        return TestSessionManagers.create(sessions, turns, factory, null, null, repository, null, null, null);
    }

    private static ChatModel simpleModel() {
        return new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }
            @Override
            public ChatResponse call(Prompt prompt) {
                return new ChatResponse(List.of(new Generation(new AssistantMessage("ok"))));
            }
        };
    }

    private static void awaitCondition(BooleanSupplier condition, Duration timeout) {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                Thread.sleep(80);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        assertTrue(condition.getAsBoolean(), "条件未在超时内满足");
    }
}
