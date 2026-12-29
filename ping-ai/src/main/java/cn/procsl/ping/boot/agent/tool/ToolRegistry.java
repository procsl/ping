package cn.procsl.ping.boot.agent.tool;

import cn.procsl.ping.boot.agent.media.MediaFileService;
import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

@Component("agentToolRegistry")
public class ToolRegistry {

    public static final Set<String> BUILTIN_NAMES = Set.of("read", "write", "edit", "shell", "glob", "grep");

    private static final List<ToolDescriptor> BUILTIN_DESCRIPTORS = builtinDescriptors();

    private final List<ToolCallback> externalCallbacks;
    private final MediaFileService mediaFiles;
    private final List<ToolDescriptor> descriptors;

    @Autowired
    public ToolRegistry(List<ToolCallbackProvider> providers, MediaFileService mediaFiles) {
        List<ToolCallback> external = new ArrayList<>();
        if (providers != null) {
            for (ToolCallbackProvider provider : providers) {
                if (provider != null) {
                    external.addAll(Arrays.asList(provider.getToolCallbacks()));
                }
            }
        }
        this.externalCallbacks = List.copyOf(external);
        this.mediaFiles = mediaFiles;
        List<ToolDescriptor> all = new ArrayList<>(BUILTIN_DESCRIPTORS);
        for (ToolCallback callback : this.externalCallbacks) {
            all.add(describe(callback));
        }
        this.descriptors = List.copyOf(all);
    }

    public ToolRegistry(List<ToolCallbackProvider> providers) {
        this(providers, null);
    }

    public List<ToolCallback> builtIn(Workspace workspace) {
        java.util.Objects.requireNonNull(workspace, "workspace 不能为空");
        List<ToolCallback> callbacks = new ArrayList<>(Arrays.asList(ToolCallbacks.from(
            new ReadTool(workspace, mediaFiles),
            new WriteTool(workspace),
            new EditTool(workspace),
            new ShellTool(workspace),
            new FileSearchTool(workspace))));
        return List.copyOf(callbacks);
    }

    public List<ToolCallback> externalCallbacks() {
        return externalCallbacks;
    }

    public ToolSet forWorkspace(Workspace workspace) {
        List<ToolCallback> callbacks = new ArrayList<>(builtIn(workspace));
        callbacks.addAll(externalCallbacks);
        return new ToolSet(callbacks);
    }

    public List<ToolDescriptor> descriptors() {
        return descriptors;
    }

    private static List<ToolDescriptor> builtinDescriptors() {
        List<ToolDescriptor> result = new ArrayList<>();
        for (Class<?> type : List.of(ReadTool.class, WriteTool.class, EditTool.class, ShellTool.class, FileSearchTool.class)) {
            for (Method method : type.getDeclaredMethods()) {
                Tool tool = method.getAnnotation(Tool.class);
                if (tool != null) {
                    String name = tool.name().isBlank() ? method.getName() : tool.name();
                    result.add(new ToolDescriptor(name, tool.description(), tool.requiresConfirmation()));
                }
            }
        }
        result.sort(java.util.Comparator.comparing(ToolDescriptor::name));
        return List.copyOf(result);
    }

    private static ToolDescriptor describe(ToolCallback callback) {
        ToolDefinition definition = callback.getToolDefinition();
        ToolMetadata metadata = callback.getToolMetadata();
        return new ToolDescriptor(definition.name(), definition.description(),
            metadata != null && metadata.requiresConfirmation());
    }

    public record ToolSet(List<ToolCallback> callbacks) {
        public ToolSet {
            callbacks = callbacks == null ? List.of() : List.copyOf(callbacks);
        }

        public boolean hasTool(String name) {
            if (name == null) return false;
            return callbacks.stream().anyMatch(cb -> cb.getToolDefinition() != null
                && name.equals(cb.getToolDefinition().name()));
        }
    }

    public record ToolDescriptor(String name, String description, boolean defaultRequiresConfirmation) {
    }
}
