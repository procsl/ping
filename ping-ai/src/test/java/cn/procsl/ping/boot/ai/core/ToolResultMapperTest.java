package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.tool.ToolResultMapper;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.part.ToolResultPart;


import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("工具结果统一映射")
class ToolResultMapperTest {

    @Test
    @DisplayName("TOOL_ERROR 前缀结果剥离前缀并标记 is_error，流式事件与共享映射一致")
    void stripsToolErrorPrefixConsistently() {
        ToolResultPart part = ToolResultPart.of(
            new ToolResponseMessage.ToolResponse("call-1", "shell", "TOOL_ERROR: 执行失败"));
        ToolResultMapper.Payload payload = ToolResultMapper.toPayload(part);
        assertEquals("call-1", payload.id());
        assertEquals("shell", payload.name());
        assertEquals("执行失败", payload.result());
        assertTrue(payload.isError());

        StreamEvent stream = EventMapper.toolResult(part);
        assertEquals("执行失败", stream.payload().get("result"));
        assertEquals(true, stream.payload().get("is_error"));
    }
}
