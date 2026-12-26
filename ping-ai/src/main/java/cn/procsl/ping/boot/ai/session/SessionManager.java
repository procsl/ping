package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.common.ServiceException;
import cn.procsl.ping.boot.ai.common.SessionMetadata;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.model.ProviderModelService;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.permission.PermissionRuleService;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.stream.StreamEvent;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import cn.procsl.ping.boot.ai.turn.SessionState;
import cn.procsl.ping.boot.ai.turn.ToolDecision;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.Session;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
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

    @Autowired
    public SessionManager(SessionLifecycleService sessionService,
                          SessionConfigService configService,
                          SessionHistoryService historyService,
                          InboxService inboxService,
                          ConversationService conversationService) {
        this.sessionService = sessionService;
        this.configService = configService;
        this.historyService = historyService;
        this.inboxService = inboxService;
        this.conversationService = conversationService;
    }

    public SessionManager(ChatModel chatModel, org.springframework.ai.session.SessionService sessions, TurnService turns,
                          ToolCallingManager tools, List<ToolCallbackProvider> providers) {
        this(components(sessions, turns,
            new ChatClientFactory(chatModel, null, sessions, tools, providers),
            null, null, null, null, null, null, null, null));
    }

    public SessionManager(org.springframework.ai.session.SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository) {
        this(components(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, null, null, null, null, null));
    }

    public SessionManager(org.springframework.ai.session.SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository,
                          MediaFileService mediaFiles) {
        this(components(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, mediaFiles, null, null, null, null));
    }

    public SessionManager(org.springframework.ai.session.SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository,
                          MediaFileService mediaFiles, ModelConfigService modelConfigs,
                          ProviderModelService providerModels) {
        this(components(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, mediaFiles, modelConfigs, providerModels, null, null));
    }

    public SessionManager(org.springframework.ai.session.SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository,
                          MediaFileService mediaFiles, ModelConfigService modelConfigs,
                          ProviderModelService providerModels, PermissionRuleService permissionRules) {
        this(components(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, mediaFiles, modelConfigs, providerModels, permissionRules, null));
    }

    public SessionManager(org.springframework.ai.session.SessionService sessions, TurnService turns,
                          ChatClientFactory chatClients, AgentConfigService agentConfigs,
                          ToolSettingService toolSettings, SessionRepository sessionRepository,
                          MediaFileService mediaFiles, ModelConfigService modelConfigs,
                          ProviderModelService providerModels, PermissionRuleService permissionRules,
                          RuntimeSettingsResolver runtimeSettings) {
        this(components(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, mediaFiles, modelConfigs, providerModels, permissionRules, runtimeSettings));
    }

    private SessionManager(Components components) {
        this(components.sessionService(), components.configService(), components.historyService(),
            components.inboxService(), components.conversationService());
    }

    private static Components components(org.springframework.ai.session.SessionService sessions, TurnService turns,
                                         ChatClientFactory chatClients,
                                         AgentConfigService agentConfigs,
                                         ToolSettingService toolSettings,
                                         SessionRepository sessionRepository,
                                         MediaFileService mediaFiles,
                                         ModelConfigService modelConfigs,
                                         ProviderModelService providerModels,
                                         PermissionRuleService permissionRules,
                                         RuntimeSettingsResolver runtimeSettings) {
        SessionLifecycleService sessionService = new SessionLifecycleService(sessions, sessionRepository, turns);
        SessionConfigService configService = new SessionConfigService(sessionService,
            runtimeSettings, agentConfigs, toolSettings, permissionRules, modelConfigs);
        SessionHistoryService historyService = new SessionHistoryService(sessionService);
        InboxService inboxService = new InboxService(sessionService, sessions, turns, mediaFiles);
        ConversationService conversationService = new ConversationService(sessionService,
            configService, inboxService, sessions, turns, chatClients, mediaFiles,
            modelConfigs, providerModels);
        inboxService.setConversationService(conversationService);
        return new Components(sessionService, configService, historyService,
            inboxService, conversationService);
    }

    public Session createSession(String title) {
        return createSession(title, null, null);
    }

    public Session createSession(String title, Long agentId) {
        return createSession(title, agentId, null);
    }

    public Session createSession(String title, Long agentId,
                                 Map<String, Boolean> toolConfirmations) {
        return createSession(title, agentId, toolConfirmations, null);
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
        Session created = sessionService.createRaw(title, archived);
        configService.applyInitialSettings(created.id(), agentId, inheritedMetadata,
            toolConfirmations, permissionRules);
        return created;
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

    private Session copySessionToNew(Session source, List<org.springframework.ai.session.SessionEvent> events) {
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

    public Flux<StreamEvent> decide(String sessionId, String questionId, List<ToolDecision> decisions) {
        return conversationService.decide(sessionId, questionId, decisions);
    }

    public SessionState state(String sessionId) {
        return conversationService.state(sessionId);
    }

    public void cancel(String sessionId) {
        conversationService.cancel(sessionId);
    }

    public Flux<StreamEvent> resume(String sessionId, long offset) {
        return conversationService.resume(sessionId, offset);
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

    private record Components(SessionLifecycleService sessionService,
                              SessionConfigService configService,
                              SessionHistoryService historyService,
                              InboxService inboxService,
                              ConversationService conversationService) {
    }
}
