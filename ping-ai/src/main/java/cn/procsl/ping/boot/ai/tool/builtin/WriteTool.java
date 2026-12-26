package cn.procsl.ping.boot.ai.tool.builtin;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.tool.ToolWorkspace;

import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** 内置文件写入工具。 */
public class WriteTool {

    private final ToolWorkspace workspace;
    private final Map<String, Object> fileLocks = new ConcurrentHashMap<>();

    public WriteTool(ToolWorkspace workspace) {
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
    }

    @Tool(name = "write", description = "新建文件或整体覆盖写入文件内容，父目录不存在时自动创建。已有文件的局部修改应优先用 edit 工具；若文件已存在且需覆盖，建议先 read 确认内容。写入前需要确认。", requiresConfirmation = true,
        resultConverter = PlainTextToolResultConverter.class)
    public String write(
        @ToolParam(description = "文件路径（相对工作区或绝对路径），参数名为 path") String path,
        @ToolParam(description = "要写入的完整文本内容") String content) {
        if (content == null) {
            throw new IllegalArgumentException("content 不能为空");
        }
        Path file = workspace.resolve(path);
        if (ReadTool.isBlockedEnv(file)) {
            throw new IllegalArgumentException("禁止写入敏感环境文件: " + file);
        }
        synchronized (fileLocks.computeIfAbsent(file.toString(), key -> new Object())) {
            if (Files.isDirectory(file)) {
                throw new IllegalArgumentException("目标是目录，无法写入: " + path);
            }
            try {
                Path parent = file.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                Files.writeString(file, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
                return "已写入 " + workspace.display(file) + "（" + content.length() + " 字符）";
            } catch (IOException error) {
                throw new IllegalArgumentException("写入文件失败: " + error.getMessage());
            }
        }
    }
}
