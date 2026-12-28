package cn.procsl.ping.boot.ai.v2.internal.context;

import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.runtime.ModelRef;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.v2.RuntimeEnvironment;
import cn.procsl.ping.boot.ai.v2.SessionRuntimeException;
import cn.procsl.ping.boot.ai.v2.input.ConfigureInput;
import cn.procsl.ping.boot.ai.v2.input.MessageInput;
import cn.procsl.ping.boot.ai.v2.input.SessionSpec;
import cn.procsl.ping.boot.ai.v2.input.ToolDecision;
import cn.procsl.ping.boot.ai.v2.output.PendingApproval;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springaicommunity.session.turn.ToolConfirmationQuestion;
import org.springframework.ai.model.tool.ToolCallDecision;
import org.springframework.ai.model.tool.ToolCallDecisions;
import org.springframework.util.StringUtils;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

public final class SessionContexts {

    private static final Set<String> CONFIG_KEYS = Set.of(
        RuntimeSettingsResolver.AGENT_DEFAULT_ID, RuntimeSettingsResolver.MODEL_DEFAULT_REF,
        RuntimeSettingsResolver.REASONING_EFFORT, RuntimeSettingsResolver.TOOLS_CONFIRMATIONS,
        RuntimeSettingsResolver.PERMISSIONS_RULES);

    private final RuntimeSettingsResolver settings;
    private final BiFunction<String, List<PermissionRule>, RuntimeEnvironment> environmentLoader;
    private final Supplier<String> defaultWorkspaceSupplier;
    private final Function<List<String>, List<String>> fileValidator;

    public SessionContexts(RuntimeSettingsResolver settings,
                           BiFunction<String, List<PermissionRule>, RuntimeEnvironment> environmentLoader,
                           Supplier<String> defaultWorkspaceSupplier,
                           Function<List<String>, List<String>> fileValidator) {
        this.settings = settings;
        this.environmentLoader = environmentLoader;
        this.defaultWorkspaceSupplier = defaultWorkspaceSupplier;
        this.fileValidator = fileValidator;
    }

    public String defaultWorkspaceId() {
        return defaultWorkspaceSupplier == null ? null : defaultWorkspaceSupplier.get();
    }

    public Map<String, Object> sessionOverrides(String sessionId) {
        Map<String, Object> values = settings.sessionOverrides(sessionId);
        return values == null ? Map.of() : values;
    }

    public void writeInitial(String sessionId, Map<String, Object> values) {
        if (values != null && !values.isEmpty()) {
            settings.writeSession(sessionId, values, List.of());
        }
    }

    public Map<String, Object> specSettings(Map<String, Object> inherited, SessionSpec spec) {
        Map<String, Object> values = new LinkedHashMap<>(inherited == null ? Map.of() : inherited);
        if (spec.agentId() != null) values.put(RuntimeSettingsResolver.AGENT_DEFAULT_ID, spec.agentId());
        if (spec.modelId() != null || StringUtils.hasText(spec.modelName())) {
            values.put(RuntimeSettingsResolver.MODEL_DEFAULT_REF,
                RuntimeSettingsResolver.modelRefValue(spec.modelId(), spec.modelName()));
        }
        if (StringUtils.hasText(spec.reasoningEffort())) {
            values.put(RuntimeSettingsResolver.REASONING_EFFORT, spec.reasoningEffort());
        }
        if (spec.toolConfirmations() != null && !spec.toolConfirmations().isEmpty()) {
            values.put(RuntimeSettingsResolver.TOOLS_CONFIRMATIONS, spec.toolConfirmations());
        }
        if (spec.permissionRules() != null && !spec.permissionRules().isEmpty()) {
            values.put(RuntimeSettingsResolver.PERMISSIONS_RULES,
                PermissionRule.normalizeForStorage(spec.permissionRules()));
        }
        if (StringUtils.hasText(spec.workspaceId())) {
            values.put(Workspaces.SESSION_WORKSPACE_KEY, spec.workspaceId());
        } else if (!values.containsKey(Workspaces.SESSION_WORKSPACE_KEY) && defaultWorkspaceId() != null) {
            values.put(Workspaces.SESSION_WORKSPACE_KEY, defaultWorkspaceId());
        }
        return values;
    }

    public MessageInput validateMessage(MessageInput input) {
        if (!StringUtils.hasText(input.text()) && input.fileIds().isEmpty()) {
            throw new SessionRuntimeException("INVALID_INPUT", "text 和 file_ids 不能同时为空");
        }
        List<String> files = fileValidator == null ? input.fileIds() : fileValidator.apply(input.fileIds());
        return new MessageInput(input.text(), files, input.delivery(), input.inputId(), input.permissionRules());
    }

    public void configure(String sessionId, ConfigureInput input) {
        for (String key : input.values().keySet()) requireConfigKey(key);
        for (String key : input.clear()) requireConfigKey(key);
        if (!input.values().isEmpty() || !input.clear().isEmpty()) {
            settings.writeSession(sessionId, input.values(), input.clear());
        }
    }

    public ConfigInfo configSummary(String sessionId) {
        RuntimeSnapshot snapshot = Objects.requireNonNull(settings.resolve(sessionId));
        ModelRef ref = snapshot.modelRef();
        Object workspace = sessionOverrides(sessionId).get(Workspaces.SESSION_WORKSPACE_KEY);
        return new ConfigInfo(snapshot.agentId(), ref == null ? null : ref.configId(),
            ref == null ? null : ref.modelName(), snapshot.reasoningEffort(),
            workspace == null ? null : workspace.toString(), snapshot.toolConfirmations());
    }

    public RuntimeEnvironment environment(String sessionId, List<PermissionRule> extraRules) {
        return environmentLoader.apply(sessionId, extraRules == null ? List.of() : extraRules);
    }

    public ToolCallDecisions toDecisions(ToolConfirmationQuestion question, List<ToolDecision> requested) {
        Map<String, ToolDecision> byKey = new LinkedHashMap<>();
        for (ToolDecision decision : requested) {
            if (byKey.put(decision.toolCallId(), decision) != null) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "重复的工具决定: " + decision.toolCallId());
            }
        }
        Set<String> known = new HashSet<>();
        List<ToolCallDecision> decisions = new ArrayList<>();
        for (ToolConfirmationQuestion.ToolCall call : question.toolCalls()) {
            if (!known.add(call.key())) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "重复的问题工具 key: " + call.key());
            }
            if (!call.awaitingDecision()) {
                decisions.add(ToolCallDecision.allow(call.key()));
                continue;
            }
            ToolDecision decision = byKey.get(call.key());
            if (decision == null) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "缺少工具调用的决定: " + call.key());
            }
            decisions.add(decision.approved() ? ToolCallDecision.allow(call.key())
                : ToolCallDecision.deny(call.key(), decision.message()));
        }
        for (String key : byKey.keySet()) {
            if (!known.contains(key)) {
                throw new SessionRuntimeException("INVALID_DECISIONS", "未知的工具调用: " + key);
            }
        }
        return new ToolCallDecisions(decisions);
    }

    public PendingApproval toPending(String questionEventId, ToolConfirmationQuestion question) {
        return new PendingApproval(questionEventId, question.toolCalls().stream()
            .map(call -> new PendingApproval.Call(call.key(), call.name(), call.arguments(), call.awaitingDecision()))
            .toList());
    }

    private static void requireConfigKey(String key) {
        if (!CONFIG_KEYS.contains(key)) {
            throw new SessionRuntimeException("INVALID_CONFIG_KEY", "不支持的会话配置 key: " + key);
        }
    }

    public record ConfigInfo(Long agentId, Long modelId, String modelName, String reasoningEffort,
                             String workspaceId, Map<String, Boolean> toolConfirmations) {
        public ConfigInfo {
            toolConfirmations = toolConfirmations == null ? Map.of() : Map.copyOf(toolConfirmations);
        }
    }
}
