package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.session.SessionManager.SendCommand;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionService;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@DisplayName("会话域架构与收件箱状态边界")
class SessionArchitectureTest {

    @Test
    @DisplayName("SessionManager 公开实例方法收敛为 9 个领域操作，无旧兼容入口")
    void narrowPublicSurface() {
        Set<String> names = Arrays.stream(SessionManager.class.getDeclaredMethods())
            .filter(m -> Modifier.isPublic(m.getModifiers()) && !Modifier.isStatic(m.getModifiers()))
            .map(Method::getName).collect(Collectors.toSet());
        assertEquals(Set.of("list", "create", "get", "latest", "update", "delete",
            "messages", "send", "changeQueue"), names);
    }

    @Test
    @DisplayName("SessionInbox 冷加载把 dispatching 归一为 queued，failed 保留")
    void coldLoadNormalizesDispatchingAndKeepsFailed() {
        SessionInbox.Item queued = SessionInbox.Item.of("进行中", List.of(), List.of(), "queue");
        Map<String, Object> dispatching = SessionInbox.toMap(queued);
        dispatching.put("status", "dispatching");
        SessionInbox.Item failed = new SessionInbox.Item("f1", "失败项", List.of(), List.of(),
            "queue", "2026-01-01T00:00:00Z", "failed");

        assertEquals("queued", SessionInbox.fromMap(dispatching).status());
        assertEquals("failed", SessionInbox.fromMap(SessionInbox.toMap(failed)).status());

        SessionService sessions = mock(SessionService.class);
        when(sessions.getEvents(org.mockito.ArgumentMatchers.eq("s1"), any())).thenReturn(List.of(
            SessionEvent.builder().sessionId("s1").type(org.springframework.ai.session.EventType.of("PING.AI.INBOX"))
                .payload(Map.of("items", List.of(dispatching, SessionInbox.toMap(failed)))).build()));
        MediaFileService media = mock(MediaFileService.class);
        SessionInbox inbox = new SessionInbox(sessions, media);
        List<SessionInbox.Item> loaded = inbox.list("s1");
        assertEquals(List.of("queued", "failed"), loaded.stream().map(SessionInbox.Item::status).toList());
    }

    @Test
    @DisplayName("SessionInbox 领取与失败状态流转：非重试错误落 failed，手动重排后可再次领取")
    void claimAndFailureLifecycle() {
        SessionService sessions = mock(SessionService.class);
        when(sessions.getEvents(org.mockito.ArgumentMatchers.anyString(), any())).thenReturn(List.of());
        MediaFileService media = mock(MediaFileService.class);
        when(media.validateForModel(any())).thenReturn(List.of());
        SessionInbox inbox = new SessionInbox(sessions, media);

        List<SessionInbox.Item> added = inbox.enqueue("s1", "任务", List.of(), List.of(), "queue", false, true);
        String id = added.get(0).id();
        SessionInbox.Item claimed = inbox.claimNext("s1");
        assertEquals("dispatching", inbox.list("s1").get(0).status());

        assertFalse(inbox.fail("s1", claimed, new RuntimeException("模型网络异常")));
        assertEquals("failed", inbox.list("s1").get(0).status());
        assertEquals(null, inbox.claimNext("s1"), "failed 项不会被后台泵自动热重试");

        inbox.applyChange("s1", id, SessionManager.QueueChange.Action.REQUEUE, null, false);
        SessionInbox.Item retried = inbox.claimNext("s1");
        assertEquals(id, retried.id());
        inbox.complete("s1", retried.id());
        assertEquals(0, inbox.list("s1").size());
    }

}
