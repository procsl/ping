package cn.procsl.ping.boot.agent.tool;

import org.springframework.ai.tool.execution.DefaultToolCallResultConverter;
import org.springframework.ai.tool.execution.ToolCallResultConverter;

import java.lang.reflect.Type;

/** 字符串工具结果原样返回，避免被默认转换器二次 JSON 序列化。 */
public final class PlainTextToolResultConverter implements ToolCallResultConverter {

    private static final DefaultToolCallResultConverter DEFAULT =
        new DefaultToolCallResultConverter();

    @Override
    public String convert(Object result, Type returnType) {
        if (result == null) {
            return "";
        }
        if (result instanceof String text) {
            return text;
        }
        return DEFAULT.convert(result, returnType);
    }
}
