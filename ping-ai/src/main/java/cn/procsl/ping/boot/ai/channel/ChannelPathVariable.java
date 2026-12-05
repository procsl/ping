package cn.procsl.ping.boot.ai.channel;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** 从通道 path 中提取路径参数，例如 /v1/ai/sessions/{session_id}/messages。 */
@Target(ElementType.PARAMETER)
@Retention(RetentionPolicy.RUNTIME)
public @interface ChannelPathVariable {

    String value();
}
