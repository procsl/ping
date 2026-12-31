package cn.procsl.ping.boot.agent.tool;

import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

@Component("agentToolRegistry")
public class ToolRegistry {

    private final List<ToolCallback> externalCallbacks;

    @Autowired
    public ToolRegistry(List<ToolCallbackProvider> providers) {
        List<ToolCallback> external = new ArrayList<>();
        if (providers != null) {
            for (ToolCallbackProvider provider : providers) {
                if (provider != null) {
                    external.addAll(Arrays.asList(provider.getToolCallbacks()));
                }
            }
        }
        this.externalCallbacks = List.copyOf(external);
    }

    public List<ToolCallback> builtIn(Workspace workspace) {
        Objects.requireNonNull(workspace, "workspace 不能为空");
        return List.copyOf(Arrays.asList(ToolCallbacks.from(
            new ReadTool(workspace),
            new WriteTool(workspace),
            new EditTool(workspace),
            new ShellTool(workspace),
            new FileSearchTool(workspace))));
    }

    public ToolSet forWorkspace(Workspace workspace) {
        List<ToolCallback> callbacks = new ArrayList<>(builtIn(workspace));
        callbacks.addAll(this.externalCallbacks);
        return new ToolSet(callbacks);
    }

    public record ToolSet(List<ToolCallback> callbacks) {
        public ToolSet {
            callbacks = callbacks == null ? List.of() : List.copyOf(callbacks);
        }
    }
}
