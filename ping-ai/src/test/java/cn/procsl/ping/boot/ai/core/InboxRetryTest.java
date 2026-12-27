package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.session.InboxItem;
import cn.procsl.ping.boot.ai.session.InboxService;
import cn.procsl.ping.boot.ai.session.InboxStore;
import cn.procsl.ping.boot.ai.session.TestSessionManagers;
import cn.procsl.ping.boot.ai.session.SessionLifecycleService;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springaicommunity.session.turn.TurnService;
import org.springaicommunity.session.turn.TurnStatus;
import org.springframework.ai.session.SessionService;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@DisplayName("Inbox 队列失败保留与恢复重试")
class InboxRetryTest {

    @Test
    @DisplayName("非繁忙执行异常标记 failed 且不再原地热重试，手动 to_queue 后重新派发成功")
    void failedItemIsRetainedAndRetriedOnDemand() throws Exception {
        SessionLifecycleService lifecycle = mock(SessionLifecycleService.class);
        SessionService sessionService = mock(SessionService.class);
        TurnService turns = mock(TurnService.class);
        TurnStatus idle = mock(TurnStatus.class);
        when(idle.isRunning()).thenReturn(false);
        when(idle.isParked()).thenReturn(false);
        when(turns.status(anyString())).thenReturn(idle);
        MediaFileService media = mock(MediaFileService.class);
        when(media.validateForModel(any())).thenReturn(List.of());

        cn.procsl.ping.boot.ai.session.InboxItemCodec codec =
            new cn.procsl.ping.boot.ai.session.InboxItemCodec();
        InboxStore store = new cn.procsl.ping.boot.ai.session.SessionEventInboxStore(sessionService, codec);
        ConversationService[] convRef = new ConversationService[1];
        InboxService service = new InboxService(lifecycle, sessionService, turns, media,
            store, codec, TestSessionManagers.providerOf(() -> convRef[0]));
        ConversationService conversation = mock(ConversationService.class);
        convRef[0] = conversation;
        when(conversation.executeQueuedTurn(eq("s1"), eq("会失败"), any(), any()))
            .thenReturn(Flux.error(new RuntimeException("模型网络异常")));

        service.addInbox("s1", "会失败", List.of(), List.of(), "queue", false);
        awaitUntil(() -> service.inbox("s1").stream()
            .anyMatch(item -> InboxItem.STATUS_FAILED.equals(item.status())), 4000);

        Thread.sleep(400);
        verify(conversation, times(1)).executeQueuedTurn(eq("s1"), eq("会失败"), any(), any());
        String failedId = service.inbox("s1").get(0).id();

        when(conversation.executeQueuedTurn(eq("s1"), eq("会失败"), any(), any()))
            .thenReturn(Flux.<StreamEvent>empty());
        service.inboxAction("s1", failedId, "to_queue", null);
        awaitUntil(() -> service.inbox("s1").isEmpty(), 4000);
        verify(conversation, times(2)).executeQueuedTurn(eq("s1"), eq("会失败"), any(), any());
    }

    @Test
    @DisplayName("进程重启冷加载时 dispatching 归一为 queued，failed 保留")
    void persistedInFlightStateRecoversToQueued() {
        Map<String, Object> base = Map.of("id", "i1", "text", "任务", "delivery", "queue");
        Map<String, Object> dispatching = new java.util.HashMap<>(base);
        dispatching.put("status", "dispatching");
        cn.procsl.ping.boot.ai.session.InboxItemCodec codec =
            new cn.procsl.ping.boot.ai.session.InboxItemCodec();
        assertEquals(InboxItem.STATUS_QUEUED, codec.fromMap(dispatching).status());

        Map<String, Object> failed = new java.util.HashMap<>(base);
        failed.put("status", "failed");
        assertEquals(InboxItem.STATUS_FAILED, codec.fromMap(failed).status());
    }

    private static void awaitUntil(java.util.function.BooleanSupplier condition, long timeoutMs)
            throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (!condition.getAsBoolean() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20);
        }
        assertTrue(condition.getAsBoolean(), "等待状态超时");
    }
}
