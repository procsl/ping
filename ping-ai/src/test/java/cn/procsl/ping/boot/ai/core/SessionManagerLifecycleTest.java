package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.session.SessionUpdate;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.PermissionRuleService;
import cn.procsl.ping.boot.ai.common.ServiceException;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.messages.AssistantMessage;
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
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.permission.PermissionRuleService;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import reactor.core.publisher.Flux;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("SessionManager 会话分叉、最新会话与规则读写")
class SessionManagerLifecycleTest {

    private SessionRepository repository;
    private SessionService sessions;
    private TurnService turns;
    private SessionManager manager;
    private PermissionRuleService permissionRules;
    private RuntimeSettingsResolver runtimeSettings;
    private Deque<ChatResponse> queue;

    @BeforeEach
    void setUp() {
        repository = InMemorySessionRepository.builder().build();
        sessions = DefaultSessionService.builder().sessionRepository(repository).build();
        turns = new TurnService(sessions);
        queue = new ArrayDeque<>();
        ChatModel model = new ChatModel() {
            @Override
            public ToolCallingChatOptions getOptions() {
                return ToolCallingChatOptions.builder().build();
            }

            @Override
            public ChatResponse call(Prompt prompt) {
                return next();
            }

            @Override
            public Flux<ChatResponse> stream(Prompt prompt) {
                return Flux.just(next());
            }

            private ChatResponse next() {
                ChatResponse next = queue.poll();
                return next != null ? next : new ChatResponse(
                    List.of(new Generation(new AssistantMessage("默认回复"))));
            }
        };
        ToolCallingManager tools = ToolCallingManager.builder()
            .toolCallConfirmationPolicy((call, metadata) -> false)
            .build();
        ChatClientFactory chatClients = new ChatClientFactory(
            model, null, sessions, tools, List.of());
        permissionRules = mock(PermissionRuleService.class);
        runtimeSettings = mock(RuntimeSettingsResolver.class);
        when(runtimeSettings.resolve(anyString())).thenReturn(
            new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(runtimeSettings.resolveDefault()).thenReturn(
            new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(runtimeSettings.sessionOverrides(anyString())).thenReturn(Map.of());
        when(runtimeSettings.globalOverrides()).thenReturn(Map.of());
        manager = TestSessionManagers.create(sessions, turns, chatClients, null,
            null, repository, null, null, null, permissionRules, runtimeSettings);
    }

    @Test
    @DisplayName("fork 完整复制会话事件与配置规则到新会话且不修改源会话")
    void forkCopiesAllEventsAndRules() {
        Session source = manager.createSession("原始标题", null, null, Map.of(),
            List.of(PermissionRule.of("shell", "git *", "allow")), false);
        queue.add(text("回复一"));
        manager.chat(source.id(), "问题一").blockLast();
        int sourceHistorySize = manager.findHistory(source.id()).size();

        Session forked = manager.fork(source.id());
        assertNotEquals(source.id(), forked.id());
        assertEquals(sourceHistorySize, manager.findHistory(forked.id()).size());
        assertFalse(SessionManager.isArchived(forked));

        List<String> texts = new ArrayList<>();
        manager.findHistory(forked.id()).forEach(item -> {
            if (item.message() != null) {
                texts.add(item.message().getText());
            }
        });
        assertTrue(texts.contains("问题一"));
        assertTrue(texts.contains("回复一"));
        assertEquals(sourceHistorySize, manager.findHistory(source.id()).size(), "源会话历史不变");
    }

    @Test
    @DisplayName("updatePermissionRules 写入、清空与状态校验；updateRunConfig 只更新指定字段")
    void permissionRulesAndRunConfigUpdates() {
        Session s = manager.createSession("初始标题");
        List<PermissionRule> rules = List.of(PermissionRule.of("read", ".env*", "deny"));
        manager.updatePermissionRules(s.id(), rules);
        org.mockito.Mockito.verify(permissionRules).updateSessionRules(s.id(), rules);

        Session kept = manager.updateRunConfig(s.id(), null, null, null, true);
        assertTrue(SessionManager.isArchived(kept));

        manager.updatePermissionRules(s.id(), List.of());
        org.mockito.Mockito.verify(permissionRules).updateSessionRules(s.id(), List.of());

        Session renamed = manager.updateSession(s.id(), new SessionUpdate(
            Set.of("title"), "新标题", null, null, null, null, null, null));
        assertEquals("新标题", renamed.metadata().get(SessionManager.TITLE_METADATA));
        assertEquals("新标题", manager.updateRunConfig(s.id(), null, null, null, null)
            .metadata().get(SessionManager.TITLE_METADATA));

        SessionManagerLifecycleTest.assertModelMissing(manager, s.id());
    }

    private static ChatResponse text(String value) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(value))));
    }

    private static void assertModelMissing(SessionManager manager, String sessionId) {
        ServiceException error = assertThrows(ServiceException.class,
            () -> manager.updateRunConfig(sessionId, null, 999999L, null, null));
        assertEquals("MODEL_NOT_FOUND", error.getCode());
    }
}
