package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.tool.ToolCallback;

import java.util.List;

public record RuntimeEnvironment(ChatModel model, String systemPrompt, List<ToolCallback> tools,
                                 ToolPermissionPolicy policy) {
    public RuntimeEnvironment {
        if (model == null) throw new IllegalArgumentException("model 不能为空");
        tools = tools == null ? List.of() : List.copyOf(tools);
    }
}
