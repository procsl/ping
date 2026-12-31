package cn.procsl.ping.boot.agent.model;

import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.prompt.ChatOptions;

public interface AgentModelProvider {

    String id();

    ChatModel chatModel();

    ChatOptions options(ModelSelection selection);
}
