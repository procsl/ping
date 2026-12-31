package cn.procsl.ping.boot.web.channel;

import cn.procsl.ping.boot.web.channel.outbound.Requester;
import cn.procsl.ping.boot.web.channel.outbound.RequesterProxy;
import cn.procsl.ping.boot.web.channel.transport.ws.WebSocketHandler;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

@Configuration(proxyBeanMethods = false)
public final class ChannelConfiguration {

    @Bean
    @ConditionalOnMissingBean(Requester.class)
    public Requester channelRequesterProxy() {
        return new RequesterProxy();
    }

    @Bean
    @ConditionalOnMissingBean(WebSocketHandler.class)
    public WebSocketHandler channelWebSocketHandler(ApplicationContext applicationContext,
                                                    JsonMapper json) {
        return new WebSocketHandler(applicationContext, json);
    }
}
