package cn.procsl.ping.boot.ai.ws;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/** WebSocket 协议 JSON：camelCase，和 assistant-ui 的 message part 字段一致。 */
@Configuration
public class WsJsonConfig {

    @Bean("wsJsonMapper")
    public JsonMapper wsJsonMapper() {
        return JsonMapper.builder().build();
    }
}
