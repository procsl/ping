package cn.procsl.ping.boot.ai.channel;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * 标记一个方法可以通过通道调用。
 *
 * <p>类似 Spring MVC 的 {@code @RequestMapping}：value 是路径，method 是逻辑方法。
 * 与具体传输无关，WebSocket、MQ 等适配器都可以驱动它。</p>
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface ChannelMapping {

    /** 请求路径，例如 /v1/ai/sessions/{session_id}/messages；支持 {name} 路径参数。 */
    String value();

    /** 逻辑方法，默认 GET。 */
    String method() default "GET";
}
