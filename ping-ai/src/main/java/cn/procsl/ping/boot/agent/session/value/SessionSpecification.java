package cn.procsl.ping.boot.agent.session.value;

import cn.procsl.ping.boot.agent.workspace.Workspace;
import org.springframework.ai.openai.OpenAiChatOptions;

import java.util.Objects;
public final class SessionSpecification {

    private final String title;
    private final OpenAiChatOptions model;
    private final Workspace workspace;
    private final String parentSessionId;

    public SessionSpecification(String title, OpenAiChatOptions model, Workspace workspace, String parentSessionId) {
        this.title = title == null || title.isBlank() ? null : title.trim();
        this.model = Objects.requireNonNull(model, "model 不能为空");
        this.workspace = Objects.requireNonNull(workspace, "workspace 不能为空");
        this.parentSessionId = parentSessionId == null || parentSessionId.isBlank() ? null : parentSessionId.trim();
    }

    public String title() {
        return title;
    }

    public OpenAiChatOptions model() {
        return model;
    }

    public Workspace workspace() {
        return workspace;
    }

    public String parentSessionId() {
        return parentSessionId;
    }
}
