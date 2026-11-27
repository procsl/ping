package cn.procsl.ping.boot.ai.channel;

import cn.procsl.ping.boot.ai.config.PingAiProperties;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * WS 连接绑定与生成中副本（Q44/Q45）：
 * - 绑定 = 最近一次发 chat 或 resume 的连接（实现约定 11），未绑定连接不推送
 * - 副本 = 当前生成中消息的全量推送帧，resume 时全量重放；轮次结束即清理，TTL 兜底
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ChannelRegistry {

    final ObjectMapper objectMapper;
    final PingAiProperties properties;

    /**
     * sessionId → 当前绑定的连接
     */
    final ConcurrentMap<Long, WebSocketSession> bindings = new ConcurrentHashMap<>();

    /**
     * 连接 id → 它绑定过的会话（断开时反解）
     */
    final ConcurrentMap<String, Set<Long>> byConnection = new ConcurrentHashMap<>();

    /**
     * sessionId → 生成中副本
     */
    final ConcurrentMap<Long, Replica> replicas = new ConcurrentHashMap<>();

    final ScheduledExecutorService sweeper = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "ai-replica-sweeper");
        t.setDaemon(true);
        return t;
    });

    {
        sweeper.scheduleAtFixedRate(this::sweepExpired,
            60, 60, TimeUnit.SECONDS);
    }

    /**
     * 生成中副本：orderId 定位消息（Q45），frames 为已推送帧的 JSON
     */
    record Replica(Long orderId, List<String> frames, long startedAt) {
    }

    public void bind(Long sessionId, WebSocketSession session) {
        bindings.put(sessionId, session);
        byConnection.computeIfAbsent(session.getId(), k -> new CopyOnWriteArraySet<>()).add(sessionId);
    }

    public void unbind(WebSocketSession session) {
        Set<Long> sessions = byConnection.remove(session.getId());
        if (sessions == null) {
            return;
        }
        for (Long sessionId : sessions) {
            bindings.remove(sessionId, session);
        }
    }

    /**
     * 推送一帧：副本激活时记录，随后发往绑定连接（实现约定 11）
     */
    public void push(Long sessionId, Object frame) {
        String json = serialize(frame);
        if (json == null) {
            return;
        }
        Replica replica = replicas.get(sessionId);
        if (replica != null) {
            synchronized (replica.frames()) {
                replica.frames().add(json);
            }
        }
        sendRaw(sessionId, json);
    }

    /**
     * 不进副本的帧（pong 等）
     */
    public void sendRaw(Long sessionId, String json) {
        WebSocketSession session = bindings.get(sessionId);
        if (session == null || !session.isOpen()) {
            return;
        }
        try {
            synchronized (session) {
                session.sendMessage(new TextMessage(json));
            }
        } catch (IOException e) {
            log.debug("WS 推送失败 session={} : {}", sessionId, e.getMessage());
        }
    }

    /**
     * 直连回发（pong），不经过会话绑定
     */
    public void reply(WebSocketSession session, Object frame) {
        String json = serialize(frame);
        if (json == null || !session.isOpen()) {
            return;
        }
        try {
            synchronized (session) {
                session.sendMessage(new TextMessage(json));
            }
        } catch (IOException e) {
            log.debug("WS 回发失败: {}", e.getMessage());
        }
    }

    /**
     * 开启/轮转副本：每次模型调用（一条 running 消息）一个副本（Q46/Q44）
     */
    public void startReplica(Long sessionId, Long orderId) {
        Replica replica = new Replica(orderId, new java.util.ArrayList<>(), System.currentTimeMillis());
        replicas.put(sessionId, replica);
    }

    /**
     * 结束副本（轮次结束 + 终态推送完成后，实现约定 1）
     */
    public void endReplica(Long sessionId) {
        replicas.remove(sessionId);
    }

    /**
     * resume：副本在且 orderId 匹配 → 全量重放，返回 true；否则 false（调用方回 resumed-by-api）
     */
    public boolean replay(Long sessionId, Long orderId) {
        Replica replica = replicas.get(sessionId);
        if (replica == null || !replica.orderId().equals(orderId)) {
            return false;
        }
        List<String> frames;
        synchronized (replica.frames()) {
            frames = List.copyOf(replica.frames());
        }
        for (String json : frames) {
            sendRaw(sessionId, json);
        }
        return true;
    }

    void sweepExpired() {
        long now = System.currentTimeMillis();
        replicas.forEach((sessionId, replica) -> {
            if (now - replica.startedAt() > properties.getStreamReplicaTtlMs()) {
                replicas.remove(sessionId, replica);
                log.debug("生成中副本超 TTL 清理 session={}", sessionId);
            }
        });
    }

    @PreDestroy
    void shutdown() {
        sweeper.shutdownNow();
    }

    String serialize(Object frame) {
        try {
            return objectMapper.writeValueAsString(frame);
        } catch (JacksonException e) {
            log.warn("WS 帧序列化失败: {}", e.getMessage());
            return null;
        }
    }
}
