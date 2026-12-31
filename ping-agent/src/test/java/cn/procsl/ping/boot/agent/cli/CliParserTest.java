package cn.procsl.ping.boot.agent.cli;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CliParserTest {

    @Test
    void parsesRunOptionsAndMessage() {
        CliInvocation invocation = CliParser.parse(new String[]{
            "run", "--format=json", "-s", "ses_1", "--dir", "/tmp/ws", "--provider", "anthropic",
            "-m", "gpt-test", "--reasoning-effort", "high", "--title", "标题", "--auto", "--timeout", "2m",
            "hello", "world"
        });

        CliInvocation.Run run = assertInstanceOf(CliInvocation.Run.class, invocation);
        CliRunOptions options = run.options();
        assertEquals("hello world", options.message());
        assertEquals("ses_1", options.sessionId());
        assertEquals("/tmp/ws", options.directory());
        assertEquals("anthropic", options.provider());
        assertEquals("gpt-test", options.model());
        assertEquals("high", options.reasoningEffort());
        assertEquals("标题", options.title());
        assertEquals(CliOutputFormat.JSON, options.format());
        assertTrue(options.autoApprove());
        assertEquals(Duration.ofMinutes(2), options.timeout());
    }

    @Test
    void parsesHelpAndRejectsConflicts() {
        assertInstanceOf(CliInvocation.Help.class, CliParser.parse(new String[]{"help"}));
        assertInstanceOf(CliInvocation.Help.class, CliParser.parse(new String[]{"run", "--help"}));
        assertThrows(CliException.class, () -> CliParser.parse(new String[]{"run", "-c", "-s", "x"}));
        assertThrows(CliException.class, () -> CliParser.parse(new String[]{"run", "--dir", "/a", "-w", "w"}));
        assertThrows(CliException.class, () -> CliParser.parse(new String[]{"run", "--unknown"}));
        assertThrows(CliException.class, () -> CliParser.parse(new String[]{"run", "--timeout", "0s"}));
    }

    @Test
    void stopsParsingOptionsAfterDoubleDash() {
        CliInvocation.Run run = assertInstanceOf(CliInvocation.Run.class,
            CliParser.parse(new String[]{"run", "--format", "json", "--", "-not-a-flag", "text"}));
        assertEquals("-not-a-flag text", run.options().message());
        assertEquals(CliOutputFormat.JSON, run.options().format());
    }
}
