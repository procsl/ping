package cn.procsl.ping.boot.ai.api.dto;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.session.SessionManager.ToolDecision;

import java.util.List;
import java.util.Map;

public final class SessionDtos {

    private SessionDtos() {
    }

    public record CreateSessionRequest(String title, Long agentId,
                                       Map<String, Boolean> toolConfirmations,
                                       Long modelId, String modelName, String reasoningEffort,
                                       String sourceSessionId, Integer userMessageIndex,
                                       List<PermissionRuleInput> permissionRules, String workspaceId) {
        public CreateSessionRequest(String title, Long agentId,
                                    Map<String, Boolean> toolConfirmations,
                                    Long modelId, String modelName, String reasoningEffort) {
            this(title, agentId, toolConfirmations, modelId, modelName, reasoningEffort, null, null, null, null);
        }

        public CreateSessionRequest(String title, Long agentId,
                                    Map<String, Boolean> toolConfirmations,
                                    Long modelId, String modelName, String reasoningEffort,
                                    String sourceSessionId, Integer userMessageIndex,
                                    List<PermissionRuleInput> permissionRules) {
            this(title, agentId, toolConfirmations, modelId, modelName, reasoningEffort,
                sourceSessionId, userMessageIndex, permissionRules, null);
        }
    }

    public record PermissionRuleInput(String tool, String resource, String effect) {
        public PermissionRule toDomain() {
            return PermissionRule.of(tool, resource, effect);
        }
    }

    public record MessageOrderRequest(List<String> orderedIds) {
    }

    public record MessageStatusRequest(String status) {
    }

    public record ChatRequest(String text, List<String> fileIds, List<String> modelFileIds,
                              String delivery, Boolean first, DecisionRequest approval,
                              String clientMessageId) {
        public ChatRequest(String text, List<String> fileIds, List<String> modelFileIds,
                           String delivery, Boolean first, DecisionRequest approval) {
            this(text, fileIds, modelFileIds, delivery, first, approval, null);
        }

        public ChatRequest(String text, List<String> fileIds, List<String> modelFileIds,
                           String delivery, Boolean first) {
            this(text, fileIds, modelFileIds, delivery, first, null, null);
        }

        public ChatRequest(String text, List<String> fileIds, List<String> modelFileIds) {
            this(text, fileIds, modelFileIds, null, null, null, null);
        }
    }

    public record DecisionRequest(String questionId, List<ToolDecision> decisions) {
    }
}
