package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.stream.StreamEvent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("Agent 统一事件协议")
class StreamEventTest {

    @Test
    @DisplayName("接受点分小写事件类型并复制负载")
    void acceptsDottedType() {
        Map<String, Object> source = new HashMap<>();
        source.put("text", "你好");
        StreamEvent event = new StreamEvent("llm.text.delta", source);
        source.put("text", "changed");

        assertEquals("llm.text.delta", event.type());
        assertEquals("你好", event.payload().get("text"));
        assertThrows(UnsupportedOperationException.class,
            () -> event.payload().put("other", "value"));
    }

    @Test
    @DisplayName("拒绝非点分或非法字符事件类型")
    void rejectsInvalidType() {
        for (String type : List.of("llm", ".llm.text", "llm..text", "LLM.text.delta",
            "llm.text-", "llm.text delta", "")) {
            assertThrows(IllegalArgumentException.class,
                () -> new StreamEvent(type, Map.of()), type);
        }
        assertTrue(new StreamEvent("ui.open_panel").payload().isEmpty());
    }
}
