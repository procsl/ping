package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.stream.EventMapper;
import cn.procsl.ping.boot.ai.stream.StreamEvent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.Usage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("LLM 事件转换")
class EventMapperTest {

    @Test
    @DisplayName("空响应不产生事件")
    void ignoresNullResponse() {
        assertTrue(EventMapper.fromResponse(null).isEmpty());
        assertTrue(EventMapper.fromResponse(new ChatResponse(List.of())).isEmpty());
    }

    @Test
    @DisplayName("缺少 usage 或 token 为空时不产生 usage 事件")
    void skipsMissingUsage() {
        ChatResponse noUsage = new ChatResponse(
            List.of(new Generation(new AssistantMessage("hi"))),
            ChatResponseMetadata.builder().usage(null).build());
        assertNull(EventMapper.usage(noUsage));

        Usage nullTokens = new Usage() {
            @Override
            public Integer getPromptTokens() {
                return null;
            }

            @Override
            public Integer getCompletionTokens() {
                return null;
            }

            @Override
            public Object getNativeUsage() {
                return null;
            }
        };
        ChatResponse missingTokens = new ChatResponse(
            List.of(new Generation(new AssistantMessage("hi"))),
            ChatResponseMetadata.builder().usage(nullTokens).build());
        assertNull(EventMapper.usage(missingTokens));
    }

    @Test
    @DisplayName("模型异常包装为错误事件")
    void mapsError() {
        StreamEvent event = EventMapper.error(new IllegalStateException("boom"));
        assertEquals("llm.error", event.type());
        assertEquals("AGENT_ERROR", event.payload().get("code"));
        assertEquals("boom", event.payload().get("message"));

        StreamEvent nested = EventMapper.error(
            new RuntimeException(new IllegalStateException("Request failed",
                new IllegalStateException("连接被拒绝"))));
        assertEquals("连接被拒绝", nested.payload().get("message"));
    }
}
