package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;

/** Agent：硬编码配置，支持流式输出与工具调用。 */
@Component
public class Agent {

    private static final String BASE_URL = "http://127.0.0.1:8888";
    private static final String API_KEY = "magpie";
    private static final String MODEL = "workbuddy-ai/hy4flash-free";
    private static final int HISTORY_LIMIT = 100;

    private static final String SYSTEM_PROMPT = """
        你是一个简洁的中文助手。需要当前时间时调用 getCurrentTime，需要计算加法时调用 add。
        回答尽量简短。
        """;

    public static final class Reply {
        private final Iterable<String> chunks;
        private final AtomicLong historyId;

        private Reply(Iterable<String> chunks, AtomicLong historyId) {
            this.chunks = chunks;
            this.historyId = historyId;
        }

        public Iterable<String> chunks() {
            return chunks;
        }

        public long historyId() {
            return historyId.get();
        }
    }

    private final ChatClient chatClient;
    private final History history;

    public Agent(History history) {
        this.history = history;
        OpenAiChatModel model = OpenAiChatModel.builder()
            .options(OpenAiChatOptions.builder()
                .baseUrl(BASE_URL)
                .apiKey(API_KEY)
                .model(MODEL)
                .build())
            .build();
        this.chatClient = ChatClient.builder(model).build();
    }

    /** 发起一轮对话；historyId 为 null 时新建历史，否则加载并继续该历史。 */
    public Reply chat(long sessionId, Long historyId, String question) {
        long parentId;
        if (historyId == null) {
            parentId = history.save(sessionId, 0, new SystemMessage(SYSTEM_PROMPT));
        } else {
            history.query(sessionId, historyId, 1);
            parentId = historyId;
        }
        long userId = history.save(sessionId, parentId, new UserMessage(question));
        List<Message> messages = history.query(sessionId, userId, HISTORY_LIMIT).items()
            .stream()
            .map(History.Entry::message)
            .toList();

        StringBuilder answer = new StringBuilder();
        AtomicLong headId = new AtomicLong(userId);
        Iterable<String> chunks = chatClient.prompt()
            .messages(messages)
            .tools(this)
            .stream()
            .content()
            .doOnNext(answer::append)
            .doOnComplete(() -> headId.set(
                history.save(sessionId, userId, new AssistantMessage(answer.toString()))))
            .doOnError(ex -> history.delete(sessionId, userId, false))
            .toIterable();
        return new Reply(chunks, headId);
    }

    @Tool(name = "getCurrentTime", description = "获取服务器当前日期时间，格式 yyyy-MM-dd HH:mm:ss")
    public String getCurrentTime() {
        String now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss"));
        System.err.println("[tool] getCurrentTime -> " + now);
        return now;
    }

    @Tool(name = "add", description = "计算两个整数的和")
    public int add(int a, int b) {
        System.err.println("[tool] add(" + a + ", " + b + ")");
        return a + b;
    }
}
