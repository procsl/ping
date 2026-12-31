package cn.procsl.ping.boot.web.channel.transport.ws;

import cn.procsl.ping.boot.web.channel.outbound.ChannelRequester;
import cn.procsl.ping.boot.web.channel.outbound.Requester;
import cn.procsl.ping.boot.web.channel.protocol.FrameWriter;
import org.springframework.web.socket.WebSocketSession;
import tools.jackson.databind.json.JsonMapper;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

final class ConnectionRegistry {

    private final JsonMapper json;
    private final Function<WebSocketSession, FrameWriter> writers;
    private final Map<String, Connection> connections = new ConcurrentHashMap<>();

    ConnectionRegistry(JsonMapper json, Function<WebSocketSession, FrameWriter> writers) {
        this.json = json;
        this.writers = writers;
    }

    void open(WebSocketSession session) {
        requester(session);
    }

    void close(WebSocketSession session) {
        Connection connection = connections.remove(session.getId());
        if (connection != null) {
            connection.requester().close("WebSocket 连接已关闭: " + session.getId());
        }
    }

    ChannelRequester requester(WebSocketSession session) {
        return connections.computeIfAbsent(session.getId(), id -> {
            if (!session.isOpen()) {
                throw new IllegalStateException("通道会话不存在或已关闭: " + id);
            }
            return new Connection(session,
                new ChannelRequester(writers.apply(session), json));
        }).requester();
    }

    Requester requester(String sessionId) {
        Connection connection = connections.get(sessionId);
        if (connection == null || !connection.session().isOpen()) {
            if (connection != null) {
                close(connection.session());
            }
            throw new IllegalStateException("通道会话不存在或已关闭: " + sessionId);
        }
        return connection.requester();
    }

    private record Connection(WebSocketSession session, ChannelRequester requester) {
    }
}
