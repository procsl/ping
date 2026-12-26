package cn.procsl.ping.boot.ai.tool;
import cn.procsl.ping.boot.ai.tool.builtin.EditTool;
import cn.procsl.ping.boot.ai.tool.builtin.FileSearchTool;
import cn.procsl.ping.boot.ai.tool.builtin.ReadTool;
import cn.procsl.ping.boot.ai.tool.builtin.ShellTool;
import cn.procsl.ping.boot.ai.tool.builtin.WriteTool;
import cn.procsl.ping.boot.ai.media.MediaFileService;

import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/** 应用内可用工具的统一注册表。 */
@Component
public class ToolRegistry {

    private final List<ToolCallback> callbacks;

    @Autowired
    public ToolRegistry(List<ToolCallbackProvider> providers, ToolWorkspace workspace,
                        Ripgrep ripgrep, MediaFileService mediaFiles) {
        List<ToolCallback> registered = new ArrayList<>();
        if (providers != null) {
            for (ToolCallbackProvider provider : providers) {
                registered.addAll(List.of(provider.getToolCallbacks()));
            }
        }
        registered.addAll(List.of(ToolCallbacks.from(
            new ReadTool(workspace, mediaFiles),
            new WriteTool(workspace),
            new EditTool(workspace),
            new ShellTool(workspace),
            new FileSearchTool(workspace, ripgrep))));
        this.callbacks = List.copyOf(registered);
    }

    public ToolRegistry(List<ToolCallbackProvider> providers, ToolWorkspace workspace,
                        Ripgrep ripgrep) {
        this(providers, workspace, ripgrep, null);
    }

    public List<ToolCallback> callbacks() {
        return callbacks;
    }

    public List<ToolDescriptor> descriptors() {
        return callbacks.stream().map(ToolRegistry::describe).toList();
    }

    private static ToolDescriptor describe(ToolCallback callback) {
        ToolDefinition definition = callback.getToolDefinition();
        ToolMetadata metadata = callback.getToolMetadata();
        return new ToolDescriptor(
            definition.name(),
            definition.description(),
            metadata != null && metadata.requiresConfirmation());
    }

    public record ToolDescriptor(String name, String description,
                                 boolean defaultRequiresConfirmation) {
    }
}
