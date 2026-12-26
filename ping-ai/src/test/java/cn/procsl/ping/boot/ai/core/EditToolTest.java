package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.tool.builtin.EditTool;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("edit 精确替换工具")
class EditToolTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("唯一匹配替换、空 new_string 删除与正则特殊字符按字面量处理")
    void uniqueReplaceAndDelete() throws IOException {
        EditTool edit = new EditTool(new ToolWorkspace(tempDir));
        Path file = tempDir.resolve("demo.txt");
        Files.writeString(file, "alpha\nprice=$5 and \\n\nbeta\n");

        String result = edit.edit("demo.txt", "price=$5 and \\n", "ok $1", null);
        assertTrue(result.contains("替换 1 处"));
        assertTrue(Files.readString(file).contains("ok $1"));

        edit.edit("demo.txt", "ok $1", "", false);
        assertFalse(Files.readString(file).contains("ok $1"));
    }

    @Test
    @DisplayName("空 old_string、old 与 new 相同、null new_string 均明确拒绝")
    void rejectsInvalidArguments() throws IOException {
        EditTool edit = new EditTool(new ToolWorkspace(tempDir));
        Files.writeString(tempDir.resolve("a.txt"), "abc");

        assertThrows(IllegalArgumentException.class, () -> edit.edit("a.txt", "", "x", false));
        assertThrows(IllegalArgumentException.class, () -> edit.edit("a.txt", "abc", "abc", false));
        assertThrows(IllegalArgumentException.class, () -> edit.edit("a.txt", "abc", null, false));
        assertThrows(IllegalArgumentException.class, () -> edit.edit(" ", "abc", "x", false));
    }

    @Test
    @DisplayName("0 匹配与多处不唯一匹配分别给出可纠正提示，replace_all 全部替换")
    void matchCountRules() throws IOException {
        EditTool edit = new EditTool(new ToolWorkspace(tempDir));
        Path file = tempDir.resolve("m.txt");
        Files.writeString(file, "foo\nbar\nfoo\n");

        IllegalArgumentException zero = assertThrows(IllegalArgumentException.class,
            () -> edit.edit("m.txt", "missing", "x", false));
        assertTrue(zero.getMessage().contains("read"));

        IllegalArgumentException multi = assertThrows(IllegalArgumentException.class,
            () -> edit.edit("m.txt", "foo", "x", false));
        assertTrue(multi.getMessage().contains("2 次") && multi.getMessage().contains("replace_all=true"));
        assertEquals("foo\nbar\nfoo\n", Files.readString(file));

        String done = edit.edit("m.txt", "foo", "x", true);
        assertTrue(done.contains("替换 2 处"));
        assertEquals("x\nbar\nx\n", Files.readString(file));
    }

    @Test
    @DisplayName("CRLF 文件保持 CRLF 换行，敏感 .env 与不存在文件被拒绝")
    void crlfAndBoundaries() throws IOException {
        EditTool edit = new EditTool(new ToolWorkspace(tempDir));
        Path crlf = tempDir.resolve("win.txt");
        Files.writeString(crlf, "first\r\nsecond\r\nthird\r\n");

        edit.edit("win.txt", "first\nsecond", "FIRST\r\nSECOND", false);
        assertEquals("FIRST\r\nSECOND\r\nthird\r\n", Files.readString(crlf));

        Files.writeString(tempDir.resolve(".env.local"), "KEY=old");
        assertThrows(IllegalArgumentException.class,
            () -> edit.edit(".env.local", "old", "new", false));
        assertThrows(IllegalArgumentException.class,
            () -> edit.edit("missing.txt", "a", "b", false));
        assertThrows(IllegalArgumentException.class,
            () -> edit.edit("win.txt", "  third  ", "third", false));
    }
}
