package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.model.ProviderModelService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class SessionManager {

    public static final String MESSAGE_QUEUED = "message.queued";
    private static final int MAX_TRACKED_CLIENT_MESSAGES = 500;

    private final SessionStore store;
    private final SessionSettings settings;
    private final SessionInbox inbox;
    private final TurnRunner runner;
    private final SessionViews views;
    private final Map<String, Set<String>> clientMessageIds = new ConcurrentHashMap<>();

    public SessionManager(SessionService sessions, SessionRepository sessionRepository,
                          TurnService turnService, RuntimeSettingsResolver runtimeSettings,
                          AgentConfigService agentConfigs, ToolSettingService toolSettings,
                          ModelConfigService modelConfigs, ChatClientFactory chatClients,
                          MediaFileService mediaFiles, ProviderModelService providerModels,
                          Workspaces workspaces, ToolRegistry toolRegistry) {
        this.store = new SessionStore(sessions, sessionRepository, turnService);
        this.settings = new SessionSettings(store, runtimeSettings, agentConfigs, toolSettings, modelConfigs, workspaces);
        this.inbox = new SessionInbox(sessions, mediaFiles);
        this.runner = new TurnRunner(store, settings, inbox, sessions, turnService, chatClients,
            mediaFiles, modelConfigs, providerModels, workspaces, toolRegistry);
        this.views = new SessionViews(store, settings, inbox, runner, mediaFiles, workspaces);
    }

    public SessionPage list(int offset, int limit) {
        return views.list(offset, limit);
    }

    public SessionView create(CreateCommand command) {
        CreateCommand cmd = command == null ? CreateCommand.empty() : command;
        if (cmd.sourceSessionId() != null && !cmd.sourceSessionId().isBlank()) {
            rejectForkOverrides(cmd);
            String sourceId = cmd.sourceSessionId().trim();
            store.require(sourceId);
            store.requireIdle(sourceId);
            List<SessionEvent> events = cmd.userMessageIndex() != null
                ? store.prefixEvents(sourceId, cmd.userMessageIndex(), true)
                : store.timelineEvents(sourceId);
            Session source = store.require(sourceId);
            Session branch = store.create(cmd.title() == null || cmd.title().isBlank()
                ? SessionStore.branchTitle(source) : cmd.title(), null);
            settings.copySettings(sourceId, branch.id());
            store.copyEvents(branch.id(), events);
            return views.toView(store.require(branch.id()));
        }
        Session created = store.create(cmd.title(), cmd.archived());
        settings.applyInitial(created.id(), cmd);
        return views.toView(created);
    }

    public SessionView get(String sessionId, Projection projection) {
        return views.find(sessionId, projection == Projection.RUNTIME);
    }

    public Optional<SessionView> latest(boolean includeArchived) {
        Session session = store.latest(includeArchived);
        return session == null ? Optional.empty() : Optional.of(views.toView(session));
    }

    @Transactional
    public SessionView update(String sessionId, UpdateCommand command) {
        UpdateCommand cmd = command == null ? UpdateCommand.empty() : command;
        store.require(sessionId);
        if (cmd.userMessageIndex() != null && cmd.userMessageIndex() < 0) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "user_message_index 不能小于 0");
        }
        if (cmd.cancel()) {
            runner.cancel(sessionId);
        }
        if (cmd.userMessageIndex() != null) {
            store.rewind(sessionId, cmd.userMessageIndex());
        }
        if (!cmd.provided().isEmpty()) {
            settings.update(sessionId, cmd);
        }
        if (cmd.generateTitle()) {
            store.generateTitle(sessionId);
        }
        return views.toView(store.require(sessionId));
    }

    public void delete(String sessionId) {
        store.delete(sessionId);
        inbox.clear(sessionId);
        settings.clearSettings(sessionId);
        clientMessageIds.remove(sessionId);
    }

    public List<MessageView> messages(String sessionId, MessageScope scope) {
        return views.messages(sessionId, scope);
    }

    public Flux<StreamEvent> send(String sessionId, SendCommand command) {
        SendCommand cmd = command == null ? SendCommand.empty() : command;
        store.require(sessionId);
        if (cmd.approval() != null) {
            return decide(sessionId, cmd);
        }
        if (cmd.clientMessageId() != null && !cmd.clientMessageId().isBlank()
                && !registerClientMessage(sessionId, cmd.clientMessageId())) {
            return Flux.empty();
        }
        Delivery delivery = cmd.delivery() == null ? Delivery.AUTO : cmd.delivery();
        if (delivery == Delivery.DIRECT) {
            return runner.chat(sessionId, cmd.text(), cmd.fileIds(), cmd.modelFileIds(), cmd.permissionRules());
        }
        if (delivery == Delivery.QUEUE || delivery == Delivery.STEER) {
            return enqueue(sessionId, cmd, delivery);
        }
        if (shouldQueue(sessionId)) {
            return enqueue(sessionId, cmd, Delivery.AUTO);
        }
        try {
            return runner.chat(sessionId, cmd.text(), cmd.fileIds(), cmd.modelFileIds(), cmd.permissionRules());
        } catch (ServiceException error) {
            if ("AGENT_BUSY".equals(error.getCode())) {
                return enqueue(sessionId, cmd, Delivery.AUTO);
            }
            throw error;
        }
    }

    public List<MessageView> changeQueue(String sessionId, QueueChange change) {
        store.require(sessionId);
        QueueChange cmd = change == null ? null : change;
        if (cmd == null) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "队列操作不能为空");
        }
        inbox.applyChange(sessionId, cmd.itemId(), cmd.action(), cmd.orderedIds(), runner.isBusy(sessionId));
        if (cmd.action() == QueueChange.Action.REQUEUE || cmd.action() == QueueChange.Action.STEER) {
            runner.scheduleDrain(sessionId);
        }
        return views.messages(sessionId, MessageScope.ALL);
    }

    public static ServiceException toServiceException(Throwable error, String sessionId) {
        return TurnRunner.toServiceException(error, sessionId);
    }

    private Flux<StreamEvent> decide(String sessionId, SendCommand cmd) {
        if ((cmd.text() != null && !cmd.text().isBlank())
                || !cmd.fileIds().isEmpty() || !cmd.modelFileIds().isEmpty()) {
            throw invalid("approval 不能与文本或附件同时发送");
        }
        Approval approval = cmd.approval();
        if (approval.questionId() == null || approval.questionId().isBlank()) {
            throw invalid("question_id 不能为空");
        }
        if (approval.decisions() == null) {
            throw invalid("decisions 不能为空");
        }
        return runner.decide(sessionId, approval.questionId(), approval.decisions(), cmd.permissionRules());
    }

    private Flux<StreamEvent> enqueue(String sessionId, SendCommand cmd, Delivery delivery) {
        String mode = delivery == Delivery.STEER ? SessionInbox.DELIVERY_STEER : SessionInbox.DELIVERY_QUEUE;
        inbox.enqueue(sessionId, cmd.text(), cmd.fileIds(), cmd.modelFileIds(), mode,
            Boolean.TRUE.equals(cmd.first()), runner.isBusy(sessionId));
        runner.scheduleDrain(sessionId);
        return Flux.just(StreamEvent.of(MESSAGE_QUEUED, Map.of("session_id", sessionId, "status", "queued")));
    }

    private boolean shouldQueue(String sessionId) {
        SessionState state = runner.stateOf(sessionId);
        return "RUNNING".equals(state.status()) || "PARKED".equals(state.status())
            || state.pendingApproval() != null;
    }

    private boolean registerClientMessage(String sessionId, String clientMessageId) {
        Set<String> seen = clientMessageIds.computeIfAbsent(sessionId, k -> ConcurrentHashMap.newKeySet());
        synchronized (seen) {
            if (seen.contains(clientMessageId)) {
                return false;
            }
            if (seen.size() >= MAX_TRACKED_CLIENT_MESSAGES) {
                String oldest = seen.iterator().next();
                seen.remove(oldest);
            }
            seen.add(clientMessageId);
            return true;
        }
    }

    private static void rejectForkOverrides(CreateCommand cmd) {
        if (cmd.agentId() != null || cmd.modelId() != null || cmd.modelName() != null
                || cmd.reasoningEffort() != null || cmd.toolConfirmations() != null
                || (cmd.permissionRules() != null && !cmd.permissionRules().isEmpty())
                || (cmd.workspaceId() != null && !cmd.workspaceId().isBlank())) {
            throw new ServiceException(400, "INVALID_ARGUMENT",
                "fork 创建不支持同时指定运行配置覆盖，请创建后再更新");
        }
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "INVALID_ARGUMENT", message);
    }

    public enum Projection { FULL, RUNTIME }

    public enum MessageScope { ALL, HISTORY, PENDING }

    public enum Delivery { AUTO, DIRECT, QUEUE, STEER }

    public enum Field {
        TITLE, AGENT_ID, MODEL_ID, MODEL_NAME, REASONING_EFFORT,
        TOOL_CONFIRMATIONS, ARCHIVED, PERMISSION_RULES
    }

    public record CreateCommand(String title, Long agentId,
                                Map<String, Boolean> toolConfirmations,
                                Long modelId, String modelName, String reasoningEffort,
                                String sourceSessionId, Integer userMessageIndex,
                                List<PermissionRule> permissionRules, Boolean archived,
                                String workspaceId) {

        public CreateCommand {
            toolConfirmations = toolConfirmations == null ? null : Map.copyOf(toolConfirmations);
            permissionRules = permissionRules == null ? null : List.copyOf(permissionRules);
        }

        public CreateCommand(String title, Long agentId, Map<String, Boolean> toolConfirmations,
                             Long modelId, String modelName, String reasoningEffort,
                             String sourceSessionId, Integer userMessageIndex,
                             List<PermissionRule> permissionRules, Boolean archived) {
            this(title, agentId, toolConfirmations, modelId, modelName, reasoningEffort,
                sourceSessionId, userMessageIndex, permissionRules, archived, null);
        }

        public static CreateCommand empty() {
            return new CreateCommand(null, null, null, null, null, null, null, null, null, null);
        }

        public static CreateCommand of(String title) {
            return new CreateCommand(title, null, null, null, null, null, null, null, null, null);
        }

        public static CreateCommand fork(String sourceSessionId, Integer userMessageIndex) {
            return new CreateCommand(null, null, null, null, null, null,
                sourceSessionId, userMessageIndex, null, null);
        }
    }

    public record UpdateCommand(Set<Field> provided, String title, Long agentId,
                                Long modelId, String modelName, String reasoningEffort,
                                Map<String, Boolean> toolConfirmations, Boolean archived,
                                List<PermissionRule> permissionRules, boolean cancel,
                                Integer userMessageIndex, boolean generateTitle) {

        private static final Set<Field> CONFIG_FIELDS = Set.of(
            Field.AGENT_ID, Field.MODEL_ID, Field.MODEL_NAME,
            Field.REASONING_EFFORT, Field.TOOL_CONFIRMATIONS);

        public UpdateCommand {
            provided = provided == null ? Set.of() : Set.copyOf(provided);
            toolConfirmations = toolConfirmations == null ? null : Map.copyOf(toolConfirmations);
            permissionRules = permissionRules == null ? null : List.copyOf(permissionRules);
        }

        public boolean has(Field field) {
            return provided.contains(field);
        }

        boolean hasAnyConfig() {
            return provided.stream().anyMatch(CONFIG_FIELDS::contains);
        }

        public static UpdateCommand empty() {
            return new UpdateCommand(Set.of(), null, null, null, null, null,
                null, null, null, false, null, false);
        }

        public static UpdateCommand title(String title) {
            return new UpdateCommand(Set.of(Field.TITLE), title, null, null, null, null,
                null, null, null, false, null, false);
        }

        public static UpdateCommand cancelAction() {
            return new UpdateCommand(Set.of(), null, null, null, null, null,
                null, null, null, true, null, false);
        }

        public static UpdateCommand rewind(int userMessageIndex) {
            return new UpdateCommand(Set.of(), null, null, null, null, null,
                null, null, null, false, userMessageIndex, false);
        }

        public static UpdateCommand permissionRules(List<PermissionRule> rules) {
            return new UpdateCommand(Set.of(Field.PERMISSION_RULES), null, null, null, null, null,
                null, null, rules, false, null, false);
        }

        public static UpdateCommand runConfig(Long agentId, Long modelId, String modelName, Boolean archived) {
            Set<Field> fields = java.util.EnumSet.noneOf(Field.class);
            if (agentId != null) fields.add(Field.AGENT_ID);
            if (modelId != null) fields.add(Field.MODEL_ID);
            if (modelName != null && !modelName.isBlank()) fields.add(Field.MODEL_NAME);
            if (archived != null) fields.add(Field.ARCHIVED);
            return new UpdateCommand(fields, null, agentId, modelId, modelName, null,
                null, archived, null, false, null, false);
        }
    }

    public record SendCommand(String text, List<String> fileIds, List<String> modelFileIds,
                                     Delivery delivery, Boolean first, Approval approval,
                                     String clientMessageId, List<PermissionRule> permissionRules) {

        public SendCommand {
            fileIds = fileIds == null ? List.of() : List.copyOf(fileIds);
            modelFileIds = modelFileIds == null ? List.of() : List.copyOf(modelFileIds);
            permissionRules = permissionRules == null ? List.of() : List.copyOf(permissionRules);
        }

        public static SendCommand empty() {
            return new SendCommand(null, List.of(), List.of(), Delivery.AUTO, null, null, null, List.of());
        }

        public static SendCommand direct(String text) {
            return direct(text, List.of(), List.of(), List.of());
        }

        public static SendCommand direct(String text, List<String> fileIds) {
            return direct(text, fileIds, List.of(), List.of());
        }

        public static SendCommand direct(String text, List<String> fileIds, List<String> modelFileIds) {
            return direct(text, fileIds, modelFileIds, List.of());
        }

        public static SendCommand direct(String text, List<String> fileIds,
                                                List<String> modelFileIds, List<PermissionRule> extraRules) {
            return new SendCommand(text, fileIds, modelFileIds, Delivery.DIRECT, null, null, null, extraRules);
        }

        public static SendCommand approve(String questionId, List<ToolDecision> decisions) {
            return approve(questionId, decisions, List.of());
        }

        public static SendCommand approve(String questionId, List<ToolDecision> decisions,
                                                 List<PermissionRule> extraRules) {
            return new SendCommand(null, List.of(), List.of(), Delivery.DIRECT, null,
                new Approval(questionId, decisions), null, extraRules);
        }
    }

    public record Approval(String questionId, List<ToolDecision> decisions) {
    }

    public record ToolDecision(String toolCallId, boolean approved, String message) {
        public ToolDecision {
            if (toolCallId == null || toolCallId.isBlank()) {
                throw new IllegalArgumentException("toolCallId 不能为空");
            }
        }
    }

    public record QueueChange(String itemId, Action action, List<String> orderedIds) {
        public enum Action { REORDER, REQUEUE, STEER, REMOVE }

        public QueueChange {
            orderedIds = orderedIds == null ? null : List.copyOf(orderedIds);
        }

        public static QueueChange reorder(List<String> orderedIds) {
            return new QueueChange(null, Action.REORDER, orderedIds);
        }

        public static QueueChange status(String messageId, String status) {
            String value = status == null ? "" : status.trim().toLowerCase(java.util.Locale.ROOT);
            return switch (value) {
                case "queue", "queued", "retry" -> new QueueChange(messageId, Action.REQUEUE, null);
                case "steer" -> new QueueChange(messageId, Action.STEER, null);
                default -> throw invalid("status 只能是 queued、retry 或 steer");
            };
        }

        public static QueueChange remove(String messageId) {
            return new QueueChange(messageId, Action.REMOVE, null);
        }
    }

    public record SessionView(String id, String title, Long agentId, Long modelId,
                              String modelName, String reasoningEffort,
                              Map<String, Boolean> toolConfirmations, boolean archived,
                              Instant createdAt, Instant expiresAt,
                              String status, String stopReason, PendingApproval pendingApproval,
                              String workspaceId, String workspaceName) {
        public SessionView(String id, String title, Long agentId, Long modelId, String modelName,
                           String reasoningEffort, Map<String, Boolean> toolConfirmations, boolean archived,
                           Instant createdAt, Instant expiresAt, String status, String stopReason,
                           PendingApproval pendingApproval) {
            this(id, title, agentId, modelId, modelName, reasoningEffort, toolConfirmations, archived,
                createdAt, expiresAt, status, stopReason, pendingApproval, null, null);
        }
    }

    public record SessionPage(long total, List<SessionView> items) {
    }

    public record MessageView(String id, String type, String text, String reasoning,
                              List<ToolCallView> toolCalls, boolean interrupted,
                              List<ToolResultView> toolResults, List<MessagePartView> parts,
                              Instant createdAt, UsageView usage,
                              List<FileAttachmentView> attachments,
                              String status, String deliveryStatus) {
    }

    public record MessagePartView(String type, String text, String id, String name, String arguments) {
    }

    public record ToolCallView(String id, String name, String arguments) {
    }

    public record ToolResultView(String id, String name, String result, boolean isError) {
    }

    public record UsageView(Integer promptTokens, Integer completionTokens, Integer totalTokens) {
    }

    public record FileAttachmentView(String id, String name, String contentType, long size) {
    }

    public record SessionState(String status, String stopReason, PendingApproval pendingApproval) {
    }

    public record PendingApproval(String questionId, List<ApprovalToolCall> toolCalls) {
    }

    public record ApprovalToolCall(String key, String name, String arguments, boolean awaitingDecision) {
    }
}
