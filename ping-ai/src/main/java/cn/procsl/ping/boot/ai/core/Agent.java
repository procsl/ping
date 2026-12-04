package cn.procsl.ping.boot.ai.core;

import cn.procsl.ping.boot.ai.core.tool.AddTool;
import cn.procsl.ping.boot.ai.core.tool.CurrentTimeTool;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.session.CreateSessionRequest;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.session.advisor.SessionAdvisors;
import org.springframework.ai.session.compaction.TurnCountTrigger;
import org.springframework.ai.session.compaction.WindowCompactionStrategy;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/** Agent：基于 Spring AI Session 的流式对话与工具调用。 */
@Component
public class Agent {

    private static final String SYSTEM_PROMPT = """
        你是一个简洁的中文助手。需要当前时间时调用 getCurrentTime，需要计算加法时调用 add。
        回答尽量简短。
        """;

    public record Reply(String sessionId, Flux<String> chunks) {
    }

    private final ChatClient chatClient;
    private final SessionService sessionService;

    public Agent(ChatModel chatModel, SessionService sessionService,
                 CurrentTimeTool currentTimeTool, AddTool addTool) {
        this.sessionService = sessionService;
        this.chatClient = ChatClient.builder(chatModel)
            .defaultSystem(SYSTEM_PROMPT)
            .defaultAdvisors(SessionAdvisors.builder(sessionService)
                .compaction(new TurnCountTrigger(20),
                    WindowCompactionStrategy.builder().lastTurns(10).build())
                .build())
            .defaultTools(currentTimeTool, addTool)
            .build();
    }

    /** 发起一轮对话；历史由 SessionAdvisors 自动读写，工具调用由 ChatClient 自动循环。 */
    public Reply chat(String sessionId, String question) {
        sessionService.findOrCreate(CreateSessionRequest.builder()
            .id(sessionId)
            .build());
        Flux<String> chunks = chatClient.prompt()
            .user(question)
            .advisors(SessionAdvisors.session(sessionId))
            .stream()
            .content();
        return new Reply(sessionId, chunks);
    }
}
