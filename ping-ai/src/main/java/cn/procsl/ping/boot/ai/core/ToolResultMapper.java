package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.messages.part.ToolResultPart;

/** 统一流式事件与历史接口的工具结果映射。 */
public final class ToolResultMapper {

    private ToolResultMapper() {
    }

    public static Payload toPayload(ToolResultPart part) {
        var response = part.toToolResponse();
        String result = response.responseData() == null ? "" : response.responseData();
        boolean resultError = ToolErrors.isError(result);
        if (resultError) {
            result = ToolErrors.strip(result);
        }
        String id = response.id() == null ? "" : response.id();
        String name = response.name() == null ? "" : response.name();
        return new Payload(id, name, result, part.isError() || resultError);
    }

    public record Payload(String id, String name, String result, boolean isError) {
    }
}
