package cn.procsl.ping.boot.ai.ws;

import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/** 注册 Agent WebSocket 端点 /v1/ai/ws。 */
@Configuration
@EnableWebSocket
public class RunWebSocketConfig implements WebSocketConfigurer {

    private final RunWebSocketHandler handler;

    public RunWebSocketConfig(RunWebSocketHandler handler) {
        this.handler = handler;
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/v1/ai/ws")
            .setAllowedOriginPatterns("*");
    }
}
