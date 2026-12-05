package cn.procsl.ping.boot.ai.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 只在需要重新录制真实模型数据时运行：
 *
 * <pre>
 * ./mvnw -pl ping-ai -Ph2 test \
 *   -Dtest=AgentRecordingTest \
 *   -Drecord.llm=true \
 *   -Dsurefire.failIfNoSpecifiedTests=false
 * </pre>
 */
@EnabledIfSystemProperty(named = "record.llm", matches = "true")
@DisplayName("录制真实模型数据")
class AgentRecordingTest {

    @Test
    void record() throws Exception {
        Path root = Path.of("src/test/resources/llm-replay");
        Files.createDirectories(root);
        try (var files = Files.list(root)) {
            files.filter(file -> file.toString().endsWith(".jsonl"))
                .filter(file -> !file.getFileName().toString().equals("error.jsonl"))
                .forEach(file -> {
                    try {
                        Files.delete(file);
                    } catch (java.io.IOException ex) {
                        throw new IllegalStateException(ex);
                    }
                });
        }
        String target = System.getProperty("record.target", "http://127.0.0.1:8888");

        try (LlmReplayServer server = LlmReplayServer.record(root, target)) {
            AgentService chat = AgentTestSupport.agent(server.baseUrl("chat-basic"));
            chat.chat("record-chat", "只回复一个词：ok");

            AgentService stream = AgentTestSupport.agent(server.baseUrl("stream-basic"));
            stream.stream("record-stream", "只回复一个词：ok").blockLast();

            AgentService tool = AgentTestSupport.agent(
                server.baseUrl("tool-call"), new CurrentTimeTool());
            AgentService.AgentResult result = tool.chat("record-tool",
                "现在几点？必须调用 getCurrentTime 工具，不要直接回答。");
            if (result.toolCalls().isEmpty()) {
                throw new IllegalStateException("模型没有调用工具，录制失败");
            }

            AgentService denied = AgentTestSupport.agent(
                server.baseUrl("tool-denied"), new CurrentTimeTool());
            denied.chat("record-denied",
                "现在几点？必须调用 getCurrentTime 工具，不要直接回答。",
                (name, arguments) -> false);

            AgentService session = AgentTestSupport.agent(server.baseUrl("session"));
            session.chat("record-session", "记住数字 42，只回答收到。");
            session.chat("record-session", "我刚才让你记住的数字是多少？只回答数字。");

            AgentService twoTurns = AgentTestSupport.agent(
                server.baseUrl("two-turns"), new CurrentTimeTool());
            twoTurns.chat("record-two-turns",
                "现在几点？必须调用 getCurrentTime 工具，不要直接回答。");
            twoTurns.chat("record-two-turns",
                "把刚才的时间再报一次，只回答时间。");
        }
    }
}
