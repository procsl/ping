package cn.procsl.ping.boot.agent.tool;

import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

import java.util.Objects;

public class WriteTool {

    private final Workspace workspace;

    public WriteTool(Workspace workspace) {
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
        String rel = workspace.relativePath(path);
        if (rel.isEmpty()) {
            throw new IllegalArgumentException("path 不能为空");
        }
        if (ReadTool.isBlockedEnv(rel)) {
            throw new IllegalArgumentException("禁止写入敏感环境文件: " + path);
        }
        synchronized (ToolFileLocks.lock(workspace, rel)) {
            if (workspace.stat(path).directory()) {
                throw new IllegalArgumentException("目标是目录，无法写入: " + path);
            }
            workspace.writeText(path, content);
            return "已写入 " + workspace.displayPath(rel) + "（" + content.length() + " 字符）";
        }
    }
}
