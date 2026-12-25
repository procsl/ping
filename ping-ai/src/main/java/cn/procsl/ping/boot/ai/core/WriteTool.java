package cn.procsl.ping.boot.ai.core;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;

/** 内置文件写入工具。 */
public class WriteTool {

    private final ToolWorkspace workspace;

    public WriteTool(ToolWorkspace workspace) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
    }

    @Tool(name = "write", description = "写入或覆盖文件内容，父目录不存在时自动创建。写入前需要确认。", requiresConfirmation = true,
        resultConverter = PlainTextToolResultConverter.class)
    public String write(
        @ToolParam(description = "文件路径，相对工作区或绝对路径") String filePath,
        @ToolParam(description = "要写入的完整文本内容") String content) {
        if (content == null) {
            throw new IllegalArgumentException("content 不能为空");
        }
        Path file = workspace.resolve(filePath);
        if (Files.isDirectory(file)) {
            throw new IllegalArgumentException("目标是目录，无法写入: " + filePath);
        }
        String text = content;
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, text, StandardCharsets.UTF_8,
                StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                StandardOpenOption.WRITE);
            return "已写入 " + workspace.display(file) + "（" + text.length() + " 字符）";
        } catch (IOException error) {
            throw new IllegalArgumentException("写入文件失败: " + error.getMessage());
        }
    }
}
