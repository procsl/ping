package cn.procsl.ping.boot.ai.session.command;

import cn.procsl.ping.boot.ai.permission.PermissionRule;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record SessionSpec(String title, Boolean archived, Long agentId, Long modelId,
                          String modelName, String reasoningEffort,
                          Map<String, Boolean> toolConfirmations,
                          List<PermissionRule> permissionRules, String workspaceId, Origin origin) {

    public SessionSpec {
        toolConfirmations = toolConfirmations == null ? null
            : Collections.unmodifiableMap(new LinkedHashMap<>(toolConfirmations));
        permissionRules = permissionRules == null ? null : List.copyOf(permissionRules);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static SessionSpec of(String title) {
        return new Builder().title(title).build();
    }

    public record Origin(String sessionId, Integer userMessageIndex) {
        public Origin {
            if (sessionId == null || sessionId.isBlank()) {
                throw new IllegalArgumentException("分支来源会话 ID 不能为空");
            }
            if (userMessageIndex != null && userMessageIndex < 0) {
                throw new IllegalArgumentException("userMessageIndex 不能小于 0");
            }
        }

        public static Origin latest(String sessionId) {
            return new Origin(sessionId, null);
        }

        public static Origin prefix(String sessionId, int userMessageIndex) {
            return new Origin(sessionId, userMessageIndex);
        }
    }

    public static final class Builder {
        private String title;
        private Boolean archived;
        private Long agentId;
        private Long modelId;
        private String modelName;
        private String reasoningEffort;
        private Map<String, Boolean> toolConfirmations;
        private List<PermissionRule> permissionRules;
        private String workspaceId;
        private Origin origin;

        public Builder title(String value) {
            this.title = value;
            return this;
        }

        public Builder archived(Boolean value) {
            this.archived = value;
            return this;
        }

        public Builder agentId(Long value) {
            this.agentId = value;
            return this;
        }

        public Builder modelId(Long value) {
            this.modelId = value;
            return this;
        }

        public Builder modelName(String value) {
            this.modelName = value;
            return this;
        }

        public Builder reasoningEffort(String value) {
            this.reasoningEffort = value;
            return this;
        }

        public Builder toolConfirmations(Map<String, Boolean> value) {
            this.toolConfirmations = value;
            return this;
        }

        public Builder permissionRules(List<PermissionRule> value) {
            this.permissionRules = value;
            return this;
        }

        public Builder workspaceId(String value) {
            this.workspaceId = value;
            return this;
        }

        public Builder origin(Origin value) {
            this.origin = value;
            return this;
        }

        public SessionSpec build() {
            return new SessionSpec(title, archived, agentId, modelId, modelName, reasoningEffort,
                toolConfirmations, permissionRules, workspaceId, origin);
        }
    }
}
