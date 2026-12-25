package cn.procsl.ping.boot.ai.core;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.model.tool.ToolCallConfirmationPolicy;
import org.springframework.ai.tool.metadata.DefaultToolMetadata;
import org.springframework.ai.tool.metadata.ToolMetadata;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("工具确认策略")
class ToolConfirmationPolicyTest {

    private static final AssistantMessage.ToolCall CALL = new AssistantMessage.ToolCall(
        "call-1", "function", "getCurrentTime", "{}");

    @Test
    @DisplayName("会话与全局配置覆盖工具默认确认标记")
    void confirmationPolicyFollowsSettings() {
        ToolMetadata confirmByDefault = new DefaultToolMetadata(false, true);
        ToolMetadata noConfirmByDefault = new DefaultToolMetadata(false, false);

        ToolCallConfirmationPolicy fallback = ChatClientFactory.confirmationPolicy(Map.of());
        assertTrue(fallback.requiresConfirmation(CALL, confirmByDefault));
        assertFalse(fallback.requiresConfirmation(CALL, noConfirmByDefault));

        ToolCallConfirmationPolicy disabled =
            ChatClientFactory.confirmationPolicy(Map.of("getCurrentTime", false));
        assertFalse(disabled.requiresConfirmation(CALL, confirmByDefault));

        ToolCallConfirmationPolicy enabled =
            ChatClientFactory.confirmationPolicy(Map.of("getCurrentTime", true));
        assertTrue(enabled.requiresConfirmation(CALL, noConfirmByDefault));
    }
}
