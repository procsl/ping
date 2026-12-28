package cn.procsl.ping.boot.ai.session.internal.turn;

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

    public PermissionToolCallback(ToolCallback delegate, ToolPermissionPolicy policy) {
        this.delegate = delegate;
        this.policy = policy;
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
        if (policy.effectOf(name, toolInput, getToolMetadata()) == PermissionEffect.DENY) {
            return DENIED_MESSAGE;
        }
        return toolContext == null ? delegate.call(toolInput) : delegate.call(toolInput, toolContext);
    }
}
