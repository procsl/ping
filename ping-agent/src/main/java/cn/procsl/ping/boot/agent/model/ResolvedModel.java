package cn.procsl.ping.boot.agent.model;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;

public record ResolvedModel(String provider, String model, String reasoningEffort,
                            ChatModel chatModel, ChatOptions options) {
}
