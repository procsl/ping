package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import cn.procsl.ping.boot.ai.turn.SessionState;
import cn.procsl.ping.boot.ai.turn.ToolDecision;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionEvent;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

@Service
public class SessionManager {

    public static final String INTERRUPTED_METADATA = SessionMetadata.INTERRUPTED;
    public static final String AGENT_ID_METADATA = SessionMetadata.AGENT_ID;
    public static final String MODEL_ID_METADATA = SessionMetadata.MODEL_ID;
    public static final String MODEL_NAME_METADATA = SessionMetadata.MODEL_NAME;
    public static final String REASONING_EFFORT_METADATA = SessionMetadata.REASONING_EFFORT;
    public static final String TITLE_METADATA = SessionMetadata.TITLE;
    public static final String DEFAULT_TITLE = SessionMetadata.DEFAULT_TITLE;
    public static final String ARCHIVED_METADATA = SessionMetadata.ARCHIVED;

    private final SessionLifecycleService sessionService;
    private final SessionConfigService configService;
    private final SessionHistoryService historyService;
    private final InboxService inboxService;
    private final ConversationService conversationService;
    private final SessionQueryService queryService;
    private final SessionSendService sendService;

    public SessionManager(SessionLifecycleService sessionService,
                          SessionConfigService configService,
                          SessionHistoryService historyService,
                          InboxService inboxService,
                          ConversationService conversationService,
                          SessionQueryService queryService,
                          SessionSendService sendService) {
        this.sessionService = sessionService;
        this.configService = configService;
        this.historyService = historyService;
        this.inboxService = inboxService;
        this.conversationService = conversationService;
        this.queryService = queryService;
        this.sendService = sendService;
    }

    public SessionView createSessionView(SessionCreateCommand cmd) {
        SessionCreateCommand command = cmd == null
            ? new SessionCreateCommand(null, null, null, null, null, null, null, null, null) : cmd;
        if (command.sourceSessionId() != null && !command.sourceSessionId().isBlank()) {
            if (command.agentId() != null || command.modelId() != null || command.modelName() != null
                    || command.reasoningEffort() != null || command.toolConfirmations() != null
                    || (command.permissionRules() != null && !command.permissionRules().isEmpty())) {
                throw new ServiceException(400, "INVALID_ARGUMENT",
                    "fork 创建不支持同时指定运行配置覆盖，请创建后再更新");
            }
            String sourceId = command.sourceSessionId().trim();
            Session forked = command.userMessageIndex() != null
                ? branch(sourceId, command.userMessageIndex())
                : fork(sourceId);
            if (command.title() != null && !command.title().isBlank()) {
                updateSession(forked.id(), SessionUpdate.titleOnly(command.title().trim()));
                forked = findSession(forked.id());
            }
            return queryService.toView(forked);
        }
        return queryService.toView(create(command));
    }

    public Session create(SessionCreateCommand cmd) {
        SessionCreateCommand command = cmd == null
            ? new SessionCreateCommand(null, null, null, null, null, null, null, null, null) : cmd;
        String title = command.title() == null || command.title().isBlank()
            ? "新会话" : command.title().trim();
        Session created = sessionService.createRaw(title, command.archived());
        configService.applyInitialSettings(created.id(), command.agentId(), command.modelId(),
            command.modelName(), command.reasoningEffort(), command.toolConfirmations(),
            command.permissionRules());
        return created;
    }

    @Transactional
    public SessionView updateSessionView(String sessionId, SessionUpdateCommand cmd) {
        SessionUpdateCommand command = cmd == null
            ? new SessionUpdateCommand(null, null, null, null, null, null, null, null, false, null, false)
            : cmd;
        state(sessionId);
        if (command.userMessageIndex() != null && command.userMessageIndex() < 0) {
            throw new ServiceException(400, "INVALID_ARGUMENT", "user_message_index 不能小于 0");
        }
        if (command.cancel()) {
            cancel(sessionId);
        }
        if (command.userMessageIndex() != null) {
            rewind(sessionId, command.userMessageIndex());
        }
        if (!command.provided().isEmpty()) {
            updateSession(sessionId, new SessionUpdate(
                command.provided(), command.title(), command.agentId(), command.modelId(),
                command.modelName(), command.reasoningEffort(),
                command.toolConfirmations(), command.archived()));
        }
        if (command.generateTitle()) {
            generateSessionTitle(sessionId);
        }
        return queryService.toView(findSession(sessionId));
    }

    public SessionPage findSessionPage(int offset, int limit) {
        return queryService.findSessions(offset, limit);
    }

    public SessionView findSessionView(String sessionId, boolean runtimeOnly) {
        return queryService.findSession(sessionId, runtimeOnly);
    }

    public List<MessageView> findMessageViews(String sessionId, String view) {
        return queryService.findMessages(sessionId, view);
    }

    public Flux<StreamEvent> sendMessage(String sessionId, SendMessageCommand cmd) {
        return sendService.sendMessage(sessionId, cmd);
    }

    public List<MessageView> reorderMessages(String sessionId, List<String> orderedIds) {
        inboxService.inboxAction(sessionId, null, "reorder", orderedIds);
        return queryService.findMessages(sessionId, "all");
    }

    public List<MessageView> updateMessageStatus(String sessionId, String messageId, String status) {
        String value = status == null ? "" : status.trim().toLowerCase();
        String action = switch (value) {
            case "queue", "queued", "retry" -> "to_queue";
            case "steer" -> "steer_now";
            default -> throw new ServiceException(400, "INVALID_ARGUMENT",
                "status 只能是 queued、retry 或 steer");
        };
        inboxService.inboxAction(sessionId, messageId, action, null);
        return queryService.findMessages(sessionId, "all");
    }

    public List<MessageView> removeMessage(String sessionId, String messageId) {
        inboxService.inboxAction(sessionId, messageId, "remove", null);
        return queryService.findMessages(sessionId, "all");
    }

    public Session createSession(String title) {
        return createDomainSession(title, null, null, null, null, null);
    }

    public Session createSession(String title, Long agentId) {
        return createDomainSession(title, agentId, null, null, null, null);
    }

    public Session createSession(String title, Long agentId,
                                 Map<String, Boolean> toolConfirmations) {
        return createDomainSession(title, agentId, toolConfirmations, null, null, null);
    }

    public Session createSession(String title, Long agentId,
                                 Map<String, Boolean> toolConfirmations,
                                 Map<String, Object> inheritedMetadata) {
        return createSession(title, agentId, toolConfirmations, inheritedMetadata, null, null);
    }

    public Session createSession(String title, Long agentId,
                                 Map<String, Boolean> toolConfirmations,
                                 Map<String, Object> inheritedMetadata,
                                 List<PermissionRule> permissionRules,
                                 Boolean archived) {
        return createDomainSession(title, agentId, toolConfirmations,
            inheritedMetadata, permissionRules, archived);
    }

    private Session createDomainSession(String title, Long agentId,
                                        Map<String, Boolean> toolConfirmations,
                                        Map<String, Object> inherited,
                                        List<PermissionRule> rules, Boolean archived) {
        Long modelId = inherited == null ? null : longValue(inherited.get(SessionMetadata.MODEL_ID));
        String modelName = inherited == null || inherited.get(SessionMetadata.MODEL_NAME) == null
            ? null : inherited.get(SessionMetadata.MODEL_NAME).toString();
        String effort = inherited == null || inherited.get(SessionMetadata.REASONING_EFFORT) == null
            ? null : inherited.get(SessionMetadata.REASONING_EFFORT).toString();
        return create(new SessionCreateCommand(title, agentId, toolConfirmations,
            modelId, modelName, effort, null, null, rules, archived));
    }

    private static Long longValue(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value == null) return null;
        try {
            return Long.valueOf(value.toString());
        } catch (NumberFormatException error) {
            return null;
        }
    }

    public Long sessionAgentId(String sessionId) {
        return configService.sessionAgentId(sessionId);
    }

    public SessionConfig sessionConfig(String sessionId) {
        return configService.sessionConfig(sessionId);
    }

    public SessionConfig sessionConfig(Session session) {
        return configService.sessionConfig(session);
    }

    public SessionConfig updateSessionConfig(String sessionId, Long agentId,
                                             Map<String, Boolean> toolConfirmations) {
        return configService.updateSessionConfig(sessionId, agentId, toolConfirmations);
    }

    public SessionConfig updateSessionConfig(String sessionId, Long agentId,
                                             Long modelId,
                                             Map<String, Boolean> toolConfirmations,
                                             String reasoningEffort) {
        return configService.updateSessionConfig(sessionId, agentId, modelId,
            toolConfirmations, reasoningEffort);
    }

    public SessionConfig updateSessionConfig(String sessionId, Long agentId,
                                             Long modelId,
                                             String modelName,
                                             Map<String, Boolean> toolConfirmations,
                                             String reasoningEffort) {
        return configService.updateSessionConfig(sessionId, agentId, modelId,
            modelName, toolConfirmations, reasoningEffort);
    }

    public Page findAgentSessions(int offset, int limit) {
        return sessionService.findAgentSessions(offset, limit);
    }

    public Session findLatestAgentSession(boolean includeArchived) {
        return sessionService.findLatestAgentSession(includeArchived);
    }

    public static boolean isArchived(Session session) {
        return SessionLifecycleService.isArchived(session);
    }

    public List<PermissionRule> sessionPermissionRules(String sessionId) {
        return configService.sessionPermissionRules(sessionId);
    }

    public Session updatePermissionRules(String sessionId, List<PermissionRule> rules) {
        return configService.updatePermissionRules(sessionId, rules);
    }

    public Session updateRunConfig(String sessionId, Long agentId, Long modelId,
                                   String modelName, Boolean archived) {
        return configService.updateRunConfig(sessionId, agentId, modelId, modelName, archived);
    }

    public Session findSession(String sessionId) {
        return sessionService.findSession(sessionId);
    }

    public Session updateSession(String sessionId, SessionUpdate update) {
        return configService.updateSession(sessionId, update);
    }

    public Session generateSessionTitle(String sessionId) {
        return sessionService.generateTitle(sessionId);
    }

    public void deleteSession(String sessionId) {
        SessionState state = conversationService.state(sessionId);
        if ("RUNNING".equals(state.status()) || state.pendingApproval() != null) {
            throw new ServiceException(409, "SESSION_BUSY",
                "会话正在运行或等待审批，无法删除: " + sessionId);
        }
        inboxService.clear(sessionId);
        configService.clearSessionSettings(sessionId);
        sendService.clearSession(sessionId);
        sessionService.delete(sessionId);
    }

    public List<HistoryItem> findHistory(String sessionId) {
        return historyService.findHistory(sessionId);
    }

    public Session branch(String sessionId, int userMessageIndex) {
        Session source = sessionService.requireSession(sessionId);
        sessionService.requireSessionIdle(sessionId);
        return copySessionToNew(source,
            sessionService.prefixEvents(sessionId, userMessageIndex, true));
    }

    public Session fork(String sessionId) {
        Session source = sessionService.requireSession(sessionId);
        sessionService.requireSessionIdle(sessionId);
        return copySessionToNew(source, sessionService.timelineEvents(sessionId));
    }

    private Session copySessionToNew(Session source, List<SessionEvent> events) {
        Session branch = sessionService.createRaw(SessionLifecycleService.branchTitle(source), null);
        configService.copySessionSettings(source.id(), branch.id());
        sessionService.copyEvents(branch.id(), events);
        return branch;
    }

    public void rewind(String sessionId, int userMessageIndex) {
        sessionService.rewind(sessionId, userMessageIndex);
    }

    public Flux<StreamEvent> chat(String sessionId, String text) {
        return conversationService.chat(sessionId, text);
    }

    public Flux<StreamEvent> chat(String sessionId, String text, List<String> fileIds) {
        return conversationService.chat(sessionId, text, fileIds);
    }

    public Flux<StreamEvent> chat(String sessionId, String text, List<String> fileIds,
                                  List<String> modelFileIds) {
        return conversationService.chat(sessionId, text, fileIds, modelFileIds);
    }

    public Flux<StreamEvent> chat(String sessionId, String text, List<String> fileIds,
                                  List<String> modelFileIds, List<PermissionRule> extraRules) {
        return conversationService.chat(sessionId, text, fileIds, modelFileIds, extraRules);
    }

    public Flux<StreamEvent> decide(String sessionId, String questionId, List<ToolDecision> decisions) {
        return conversationService.decide(sessionId, questionId, decisions);
    }

    public Flux<StreamEvent> decide(String sessionId, String questionId, List<ToolDecision> decisions,
                                    List<PermissionRule> extraRules) {
        return conversationService.decide(sessionId, questionId, decisions, extraRules);
    }

    public SessionState state(String sessionId) {
        return conversationService.state(sessionId);
    }

    public SessionState stateOf(String sessionId) {
        return conversationService.stateOf(sessionId);
    }

    public void cancel(String sessionId) {
        conversationService.cancel(sessionId);
    }

    public List<InboxItem> inbox(String sessionId) {
        return inboxService.inbox(sessionId);
    }

    public List<InboxItem> addInbox(String sessionId, String text, List<String> fileIds,
                                    List<String> modelFileIds, String delivery, boolean first) {
        return inboxService.addInbox(sessionId, text, fileIds, modelFileIds, delivery, first);
    }

    public List<InboxItem> inboxAction(String sessionId, String itemId, String action,
                                       List<String> orderedIds) {
        return inboxService.inboxAction(sessionId, itemId, action, orderedIds);
    }

    public static ServiceException toServiceException(Throwable error, String sessionId) {
        return ConversationService.toServiceException(error, sessionId);
    }
}
