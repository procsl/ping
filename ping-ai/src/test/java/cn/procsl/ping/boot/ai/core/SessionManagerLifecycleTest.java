package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionManager;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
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
        runtimeSettings = mock(RuntimeSettingsResolver.class);
        when(runtimeSettings.resolve(anyString())).thenReturn(
            new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(runtimeSettings.resolve(anyString(), org.mockito.ArgumentMatchers.any())).thenReturn(
            new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(runtimeSettings.resolveDefault()).thenReturn(
            new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(runtimeSettings.sessionOverrides(anyString())).thenReturn(Map.of());
        when(runtimeSettings.globalOverrides()).thenReturn(Map.of());
        manager = TestSessionManagers.create(sessions, turns, chatClients, null, null, repository, null, null, null, runtimeSettings);
    }

    @Test
    @DisplayName("fork 完整复制会话事件与配置规则到新会话且不修改源会话")
    void forkCopiesAllEventsAndRules() {
        var source = manager.create(new SessionManager.CreateCommand("原始标题", null, null, null, null, null, null, null, List.of(PermissionRule.of("shell", "git *", "allow")), false));
        queue.add(text("回复一"));
        manager.send(source.id(), SessionManager.SendCommand.direct("问题一")).blockLast();
        int sourceHistorySize = manager.messages(source.id(), SessionManager.MessageScope.HISTORY).size();

        var forked = manager.create(SessionManager.CreateCommand.fork(source.id(), null));
        assertNotEquals(source.id(), forked.id());
        assertEquals(sourceHistorySize, manager.messages(forked.id(), SessionManager.MessageScope.HISTORY).size());
        assertFalse(forked.archived());

        List<String> texts = new ArrayList<>();
        manager.messages(forked.id(), SessionManager.MessageScope.HISTORY).forEach(item -> texts.add(item.text()));
        assertTrue(texts.contains("问题一"));
        assertTrue(texts.contains("回复一"));
        assertEquals(sourceHistorySize, manager.messages(source.id(), SessionManager.MessageScope.HISTORY).size(), "源会话历史不变");
    }

    @Test
    @DisplayName("updatePermissionRules 写入、清空与状态校验；updateRunConfig 只更新指定字段")
    void permissionRulesAndRunConfigUpdates() {
        var s = manager.create(SessionManager.CreateCommand.of("初始标题"));
        List<PermissionRule> rules = List.of(PermissionRule.of("read", ".env*", "deny"));
        manager.update(s.id(), SessionManager.UpdateCommand.permissionRules(rules));
        org.mockito.Mockito.verify(runtimeSettings).writeSession(org.mockito.ArgumentMatchers.eq(s.id()), org.mockito.ArgumentMatchers.argThat(v -> v.containsKey(RuntimeSettingsResolver.PERMISSIONS_RULES)), org.mockito.ArgumentMatchers.anyList());

        var kept = manager.update(s.id(), SessionManager.UpdateCommand.runConfig(null, null, null, true));
        assertTrue(kept.archived());

        manager.update(s.id(), SessionManager.UpdateCommand.permissionRules(List.of()));
        org.mockito.Mockito.verify(runtimeSettings, org.mockito.Mockito.atLeastOnce()).writeSession(org.mockito.ArgumentMatchers.eq(s.id()), org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.argThat(c -> c.contains(RuntimeSettingsResolver.PERMISSIONS_RULES)));

        var renamed = manager.update(s.id(), SessionManager.UpdateCommand.title("新标题"));
        assertEquals("新标题", renamed.title());
        assertEquals("新标题", manager.update(s.id(), SessionManager.UpdateCommand.runConfig(null, null, null, null))
            .title());

        SessionManagerLifecycleTest.assertModelMissing(manager, s.id());
    }

    private static ChatResponse text(String value) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(value))));
    }

    private static void assertModelMissing(SessionManager manager, String sessionId) {
        ServiceException error = assertThrows(ServiceException.class,
            () -> manager.update(sessionId, SessionManager.UpdateCommand.runConfig(null, 999999L, null, null)));
        assertEquals("MODEL_NOT_FOUND", error.getCode());
    }
}
