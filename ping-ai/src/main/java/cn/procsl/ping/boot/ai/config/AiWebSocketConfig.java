package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.channel.AiWebSocketHandler;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

/**
 * WS 端点注册（Q50：/ai/channel；Q38：暂不做登录校验）
 */
@Configuration
@EnableWebSocket
@RequiredArgsConstructor
public class AiWebSocketConfig implements WebSocketConfigurer {

    final AiWebSocketHandler handler;

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(handler, "/ai/channel").setAllowedOrigins("*");
    }
}
