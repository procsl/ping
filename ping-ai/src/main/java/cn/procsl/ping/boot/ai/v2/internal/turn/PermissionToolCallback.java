package cn.procsl.ping.boot.ai.v2.internal.turn;

import cn.procsl.ping.boot.ai.permission.PermissionEffect;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.metadata.ToolMetadata;

public final class PermissionToolCallback implements ToolCallback {

    public static final String DENIED_MESSAGE = "权限策略拒绝执行该工具调用";

    private final ToolCallback delegate;
    private final ToolPermissionPolicy policy;
    private final Listener listener;

    public PermissionToolCallback(ToolCallback delegate, ToolPermissionPolicy policy, Listener listener) {
        this.delegate = delegate;
        this.policy = policy;
        this.listener = listener;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return call(toolInput, null);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        String name = getToolDefinition().name();
        if (listener != null) listener.onCall(name, toolInput);
        if (policy.effectOf(name, toolInput, getToolMetadata()) == PermissionEffect.DENY) {
            if (listener != null) listener.onResult(name, DENIED_MESSAGE);
            return DENIED_MESSAGE;
        }
        String output = toolContext == null ? delegate.call(toolInput) : delegate.call(toolInput, toolContext);
        if (listener != null) listener.onResult(name, output == null ? "" : output);
        return output;
    }

    public interface Listener {
        void onCall(String name, String arguments);

        void onResult(String name, String output);
    }
}
