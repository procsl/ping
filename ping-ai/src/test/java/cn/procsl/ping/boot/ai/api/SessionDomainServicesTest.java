package cn.procsl.ping.boot.ai.api;

import cn.procsl.ping.boot.ai.session.TestSessionManagers;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.session.*;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import cn.procsl.ping.boot.ai.turn.SessionState;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.Session;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("SessionManager 入口与内聚收发/查询组件")
class SessionDomainServicesTest {

    @Test
    @DisplayName("SessionSendService 对相同 client_message_id 只执行一次")
    void clientMessageIdDeduplicatesSend() {
        ConversationService conversations = mock(ConversationService.class);
        InboxService inbox = mock(InboxService.class);
        when(conversations.state("s1")).thenReturn(new SessionState("IDLE", null, null));
        when(conversations.chat(eq("s1"), eq("hi"), anyList(), anyList())).thenReturn(Flux.empty());
        SessionSendService service = new SessionSendService(conversations, inbox);

        service.sendMessage("s1", sendCmd("hi", "cm-1")).blockLast();
        service.sendMessage("s1", sendCmd("hi", "cm-1")).blockLast();

        verify(conversations, times(1)).chat(eq("s1"), eq("hi"), anyList(), anyList());
    }

    @Test
    @DisplayName("SessionQueryService 轻量 runtime 投影跳过配置解析，pending 视图跳过历史")
    void lightweightProjectionsSkipHeavyQueries() {
        SessionLifecycleService lifecycle = mock(SessionLifecycleService.class);
        SessionConfigService config = mock(SessionConfigService.class);
        SessionHistoryService history = mock(SessionHistoryService.class);
        InboxService inbox = mock(InboxService.class);
        ConversationService conversations = mock(ConversationService.class);
        Session session = Session.builder().id("s1")
            .metadata(Map.of(SessionManager.TITLE_METADATA, "轻量标题"))
            .createdAt(Instant.now()).build();
        when(lifecycle.findSession("s1")).thenReturn(session);
        when(conversations.stateOf("s1")).thenReturn(new SessionState("RUNNING", null, null));
        InboxItem queued = InboxItem.of("排队项", List.of(), List.of(), "queue");
        when(inbox.inbox("s1")).thenReturn(List.of(queued));

        SessionQueryService query = new SessionQueryService(
            lifecycle, config, history, inbox, conversations, mock(MediaFileService.class));

        SessionView runtime = query.findSession("s1", true);
        assertEquals("轻量标题", runtime.title());
        assertEquals("RUNNING", runtime.status());
        verify(config, never()).sessionConfig(any(Session.class));

        List<MessageView> pending = query.findMessages("s1", "pending");
        assertEquals(1, pending.size());
        assertEquals("queue", pending.get(0).deliveryStatus());
        verify(history, never()).findHistory(anyString());
    }

    @Test
    @DisplayName("SessionManager 入口拦截 fork 冲突字段，正常创建写入强类型初始权限规则")
    void managerCreateSessionViewRules() {
        SessionLifecycleService lifecycle = mock(SessionLifecycleService.class);
        SessionConfigService config = mock(SessionConfigService.class);
        SessionHistoryService history = mock(SessionHistoryService.class);
        InboxService inbox = mock(InboxService.class);
        ConversationService conversations = mock(ConversationService.class);
        SessionQueryService query = mock(SessionQueryService.class);
        SessionSendService send = mock(SessionSendService.class);
        SessionManager manager = new SessionManager(
            lifecycle, config, history, inbox, conversations, query, send);

        SessionCreateCommand conflict = new SessionCreateCommand(
            null, null, null, 99L, null, null, "src", null, null);
        assertThrows(ServiceException.class, () -> manager.createSessionView(conflict));
        verify(lifecycle, never()).requireSession(anyString());
        verify(lifecycle, never()).createRaw(any(), any());

        Session created = Session.builder().id("n1")
            .metadata(Map.of(SessionManager.TITLE_METADATA, "新")).createdAt(Instant.now()).build();
        when(lifecycle.createRaw("新", null)).thenReturn(created);
        SessionView expected = mock(SessionView.class);
        when(query.toView(created)).thenReturn(expected);
        List<PermissionRule> rules = List.of(PermissionRule.of("shell", "git *", "allow"));
        SessionCreateCommand create = new SessionCreateCommand(
            "新", null, null, null, null, null, null, null, rules);

        assertEquals(expected, manager.createSessionView(create));
        verify(config).applyInitialSettings(eq("n1"), isNull(), isNull(), isNull(), isNull(), isNull(), eq(rules));
    }

    @Test
    @DisplayName("SessionSendService 在会话运行中时自动入队而不调用新回合 chat")
    void sendServiceAutoQueuesWhenRunning() {
        ConversationService conversations = mock(ConversationService.class);
        InboxService inbox = mock(InboxService.class);
        when(conversations.state("s1")).thenReturn(new SessionState("RUNNING", null, null));

        SessionSendService send = new SessionSendService(conversations, inbox);
        List<StreamEvent> events = send.sendMessage("s1", sendCmd("排队消息", null)).collectList().block();

        assertEquals(1, events.size());
        assertEquals(SessionSendService.MESSAGE_QUEUED, events.get(0).type());
        verify(inbox).addInbox("s1", "排队消息", List.of(), List.of(), "queue", false);
        verify(conversations, never()).chat(anyString(), any(), anyList(), anyList());
    }

    private static SendMessageCommand sendCmd(String text, String clientId) {
        return new SendMessageCommand(text, List.of(), List.of(), null, null, null, clientId);
    }
}
