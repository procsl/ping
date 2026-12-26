package cn.procsl.ping.boot.ai.core;
import cn.procsl.ping.boot.ai.tool.builtin.FileSearchTool;
import cn.procsl.ping.boot.ai.tool.builtin.ReadTool;
import cn.procsl.ping.boot.ai.tool.builtin.ShellTool;
import cn.procsl.ping.boot.ai.tool.builtin.WriteTool;
import cn.procsl.ping.boot.ai.tool.Ripgrep;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("内置文件与 Shell 工具")
class WorkspaceToolsTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("读取按 OpenCode 格式输出、支持 0-based 行范围与文件建议")
    void readAndWrite() throws IOException {
        ToolWorkspace workspace = new ToolWorkspace(tempDir);
        WriteTool write = new WriteTool(workspace);
        ReadTool read = new ReadTool(workspace);

        String written = write.write("docs/demo.txt", "第一行\n第二行\n第三行\n");
        assertTrue(written.contains("docs/demo.txt"));
        assertTrue(Files.exists(tempDir.resolve("docs/demo.txt")));

        String content = read.read("docs/demo.txt", 1, 2);
        assertTrue(content.startsWith("<file>\n"));
        assertTrue(content.contains("00002| 第二行"));
        assertTrue(content.contains("00003| 第三行"));
        assertFalse(content.contains("第一行"));
        assertTrue(content.contains("(File has more lines. Use 'offset' parameter to read beyond line 3)"));

        String full = read.read("docs/demo.txt", null, null);
        assertTrue(full.contains("(End of file - total 4 lines)"));

        IllegalArgumentException missing = assertThrows(IllegalArgumentException.class,
            () -> read.read("docs/demo.tx", null, null));
        assertTrue(missing.getMessage().contains("Did you mean one of these?"));
        assertTrue(missing.getMessage().contains("docs/demo.txt"));

        Files.writeString(tempDir.resolve(".env"), "SECRET=1");
        assertThrows(IllegalArgumentException.class,
            () -> read.read(".env", null, null));
        Files.write(tempDir.resolve("data.bin"), new byte[]{0, 1, 2, 3});
        assertThrows(IllegalArgumentException.class,
            () -> read.read("data.bin", null, null));
    }

    @Test
    @DisplayName("Shell 执行、超时终止与输出截断")
    void shell() throws IOException {
        ToolWorkspace workspace = new ToolWorkspace(tempDir);
        ShellTool shell = new ShellTool(workspace);
        Files.createDirectories(tempDir.resolve("sub"));

        String output = shell.shell(
            "printf 'hello'; printf 'err' >&2; exit 3", 5000L, "验证输出与退出码");
        assertTrue(output.contains("退出码: 3"));
        assertTrue(output.contains("hello"));
        assertTrue(output.contains("err"));

        String pwd = shell.shell("pwd", 5000L, "查看当前目录");
        assertTrue(pwd.contains(tempDir.toAbsolutePath().normalize().toString()));

        long started = System.nanoTime();
        String timeout = shell.shell("sleep 5", 300L, "验证超时");
        long elapsedMs = (System.nanoTime() - started) / 1_000_000;
        assertTrue(timeout.contains("(Command timed out after 300 ms)"));
        assertTrue(elapsedMs < 3000, "超时命令应立即终止");

        String large = shell.shell(
            "yes a | head -c 40000", 5000L, "验证输出截断");
        String noNewline = shell.shell(
            "head -c 200000 /dev/zero | tr '\\0' 'a'", 5000L, "验证无换行输出截断");
        assertTrue(noNewline.contains("(Output was truncated due to length limit)"));
        assertTrue(large.contains("(Output was truncated due to length limit)"));

        assertThrows(IllegalArgumentException.class,
            () -> shell.shell("echo hi", -1L, "无效超时"));
        assertThrows(IllegalArgumentException.class,
            () -> shell.shell("echo hi", 0L, "无效超时"));
        String noDescription = shell.shell("echo ok", 5000L, " ");
        assertTrue(noDescription.contains("ok"));

        String headTail = shell.shell(
            "printf 'H%.0s' {1..35000}; printf 'TAIL_END_MARK'",
            5000L, null);
        assertTrue(headTail.contains("(Output was truncated due to length limit)"));
        assertTrue(headTail.endsWith("TAIL_END_MARK\n\n(Output was truncated due to length limit)"));
    }

    @Test
    @DisplayName("基于 ripgrep 的 glob 与 grep 搜索")
    void searchFiles() throws IOException {
        Files.createDirectories(tempDir.resolve(".git"));
        Files.writeString(tempDir.resolve(".gitignore"), "node_modules/\ntarget/\n");
        Path src = Files.createDirectories(tempDir.resolve("src"));
        Path nodeModules = Files.createDirectories(tempDir.resolve("node_modules"));
        Path target = Files.createDirectories(tempDir.resolve("target"));
        Path javaFile = Files.writeString(src.resolve("A.java"),
            "class A { String value = \"needle\"; }\n");
        Path textFile = Files.writeString(src.resolve("B.txt"), "needle in text\n");
        Files.writeString(nodeModules.resolve("skip.js"), "needle\n");
        Files.writeString(target.resolve("skip.txt"), "needle\n");
        Files.setLastModifiedTime(javaFile, FileTime.fromMillis(1_700_000_002_000L));
        Files.setLastModifiedTime(textFile, FileTime.fromMillis(1_700_000_001_000L));

        ToolWorkspace workspace = new ToolWorkspace(tempDir);
        FileSearchTool search = new FileSearchTool(workspace, new Ripgrep(""));

        String glob = search.glob("**/*.java", null);
        assertTrue(glob.contains(javaFile.toAbsolutePath().normalize().toString()));
        assertFalse(glob.contains("skip.js"));

        String globSorted = search.glob("**/*", "src");
        String firstLine = globSorted.split("\n")[0];
        assertTrue(firstLine.endsWith("src/A.java"));

        String grep = search.grep("needle", null, null);
        assertTrue(grep.startsWith("Found 2 matches"));
        assertTrue(grep.contains(javaFile.toAbsolutePath().normalize() + ":"));
        assertTrue(grep.contains("  Line 1: class A { String value = \"needle\"; }"));
        assertFalse(grep.contains("node_modules"));
        assertFalse(grep.contains("target/skip.txt"));

        String filtered = search.grep("needle", null, "**/*.java");
        assertTrue(filtered.contains("src/A.java:"));
        assertFalse(filtered.contains("src/B.txt"));

        assertEquals("No files found", search.grep("not-exists-pattern", null, null));
        assertThrows(IllegalArgumentException.class,
            () -> search.grep(" ", null, null));
        assertThrows(IllegalStateException.class,
            () -> search.grep("[invalid", null, null));
    }

    @Test
    @DisplayName("write 拒绝 null 内容避免误清空已有文件")
    void writeNullContentFails() {
        WriteTool write = new WriteTool(new ToolWorkspace(tempDir));
        assertThrows(IllegalArgumentException.class, () -> write.write("keep.txt", null));
    }

    @Test
    @DisplayName("glob 先按修改时间全局排序再截取前 100 条")
    void globSortsAllMatchesBeforeLimit() throws Exception {
        ToolWorkspace workspace = new ToolWorkspace(tempDir);
        FileSearchTool search = new FileSearchTool(workspace, new Ripgrep(""));
        for (int i = 0; i < 120; i++) {
            Path file = Files.writeString(tempDir.resolve(String.format("f%03d.txt", i)), "x");
            Files.setLastModifiedTime(file, FileTime.fromMillis(1_700_000_000_000L + i * 1000L));
        }
        String glob = search.glob("*.txt", null);
        String first = glob.split("\n")[0];
        assertTrue(first.endsWith("f119.txt"), "最新文件应排第一，实际: " + first);
    }

    @Test
    @DisplayName("工具回调结果原样返回，不被 JSON 二次转义")
    void toolResultsArePlainText() {
        ToolWorkspace workspace = new ToolWorkspace(tempDir);
        ToolRegistry registry = new ToolRegistry(List.of(), workspace, new Ripgrep(""));
        var write = registry.callbacks().stream()
            .filter(callback -> "write".equals(callback.getToolDefinition().name()))
            .findFirst()
            .orElseThrow();
        var read = registry.callbacks().stream()
            .filter(callback -> "read".equals(callback.getToolDefinition().name()))
            .findFirst()
            .orElseThrow();

        String written = write.call("{\"path\":\"plain.txt\",\"content\":\"第一行\\n第二行\"}");
        assertFalse(written.startsWith("\""));
        assertTrue(written.contains("已写入 plain.txt"));

        String content = read.call("{\"path\":\"plain.txt\"}");
        assertFalse(content.startsWith("\""));
        assertTrue(content.startsWith("<file>\n00001| 第一行\n00002| 第二行"));
        assertFalse(content.contains("\\n"));
    }

    @Test
    @DisplayName("工具注册名与默认确认标记")
    void registersToolsWithConfirmationDefaults() {
        ToolWorkspace workspace = new ToolWorkspace(tempDir);
        ToolRegistry registry = new ToolRegistry(List.of(), workspace, new Ripgrep(""));
        Map<String, Boolean> tools = registry.descriptors().stream()
            .collect(Collectors.toMap(ToolRegistry.ToolDescriptor::name,
                ToolRegistry.ToolDescriptor::defaultRequiresConfirmation));

        assertEquals(Map.of(
            "read", false,
            "write", true,
            "edit", true,
            "shell", true,
            "glob", false,
            "grep", false), tools);
    }
}
