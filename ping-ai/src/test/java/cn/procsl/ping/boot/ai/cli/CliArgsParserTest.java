package cn.procsl.ping.boot.ai.cli;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("CLI 参数解析器")
class CliArgsParserTest {

    @Test
    @DisplayName("完整参数、长短选项、等号与紧邻短参取值、重复 -f、位置参数拼接")
    void parsesAllFlags() {
        CliRunOptions o = CliArgsParser.parse(new String[]{
            "-m", "provider/model-x", "--agent=reviewer", "-s", "ses_123", "--fork",
            "-f", "a.java", "--file=b.java", "--format=json", "--auto", "--archived",
            "--dir=/tmp/work", "--title", "CI 审查", "--permission", "shell:git *:allow",
            "--server=http://localhost:4096/", "请审查", "这段代码"
        });

        assertEquals("http://localhost:4096", o.server());
        assertEquals("provider/model-x", o.model());
        assertEquals("reviewer", o.agent());
        assertEquals("ses_123", o.sessionId());
        assertFalse(o.continueLast());
        assertTrue(o.fork());
        assertEquals(List.of("a.java", "b.java"), o.files());
        assertEquals("json", o.format());
        assertTrue(o.auto());
        assertTrue(o.archived());
        assertEquals("/tmp/work", o.dir());
        assertEquals("CI 审查", o.title());
        assertEquals(List.of("shell:git *:allow"), o.permissions());
        assertFalse(o.help());
        assertEquals("请审查 这段代码", o.prompt());
        assertEquals("http://127.0.0.1:10001",
            CliArgsParser.parse(new String[]{"hi"}).server());

        assertEquals("gpt-5", CliArgsParser.parse(new String[]{"-mgpt-5", "hi"}).model());
        assertEquals("ses_1", CliArgsParser.parse(new String[]{"-s=ses_1", "hi"}).sessionId());
        assertEquals("http://127.0.0.1:9999",
            CliArgsParser.parse(new String[]{"--attach", "http://127.0.0.1:9999", "hi"}).server());
        assertTrue(CliArgsParser.parse(new String[]{"-c", "继续"}).continueLast());
    }

    @Test
    @DisplayName("-- 之后全部视为位置参数，即使以 - 开头")
    void doubleDashStopsOptionParsing() {
        CliRunOptions o = CliArgsParser.parse(new String[]{"--", "--not-a-flag", "-x"});
        assertEquals("--not-a-flag -x", o.prompt());
    }

    @Test
    @DisplayName("各类非法参数组合抛出 CliUsageException")
    void rejectsInvalidCombinations() {
        assertUsageError(new String[0]); // 缺 prompt
        assertUsageError(new String[]{"   "});
        assertUsageError(new String[]{"--unknown", "hi"});
        assertUsageError(new String[]{"-z", "hi"});
        assertUsageError(new String[]{"--model"}); // 缺取值
        assertUsageError(new String[]{"--format", "xml", "hi"});
        assertUsageError(new String[]{"--session", "s1", "--continue", "hi"});
        assertUsageError(new String[]{"--fork", "hi"});
        assertUsageError(new String[]{"--permission", "bad-format", "hi"});
        assertUsageError(new String[]{"--permission", "shell:cmd:bad-effect", "hi"});
        assertUsageError(new String[]{"--auto=true", "hi"});
        assertUsageError(new String[]{"--help=yes"});
        assertUsageError(new String[]{"-cyes", "hi"});
        assertUsageError(new String[]{"-hfoo"});
    }

    @Test
    @DisplayName("--help / -h 不要求 prompt；仅附件无文本时允许")
    void helpAndFileOnlyAllowed() {
        assertTrue(CliArgsParser.parse(new String[]{"--help"}).help());
        assertTrue(CliArgsParser.parse(new String[]{"-h"}).help());
        CliRunOptions fileOnly = CliArgsParser.parse(new String[]{"-f", "Main.java"});
        assertEquals("", fileOnly.prompt());
        assertEquals(List.of("Main.java"), fileOnly.files());
    }

    private static void assertUsageError(String[] args) {
        assertThrows(CliUsageException.class, () -> CliArgsParser.parse(args),
            "应拒绝参数: " + String.join(" ", args));
    }
}
