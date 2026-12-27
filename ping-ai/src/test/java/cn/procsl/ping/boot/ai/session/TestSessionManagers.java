package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.model.ProviderModelService;
import cn.procsl.ping.boot.ai.permission.ToolPermissionPolicy;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.runtime.RuntimeSnapshot;
import cn.procsl.ping.boot.ai.session.SessionManager.MessageScope;
import cn.procsl.ping.boot.ai.session.SessionManager.MessageView;
import cn.procsl.ping.boot.ai.session.SessionManager.QueueChange;
import cn.procsl.ping.boot.ai.tool.ToolRegistry;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import cn.procsl.ping.boot.ai.workspace.TestWorkspaces;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.session.SessionService;
import org.springframework.ai.tool.ToolCallbackProvider;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

public final class TestSessionManagers {

    private TestSessionManagers() {
    }

    public static SessionManager create(ChatModel model, SessionService sessions,
                                        SessionRepository repository, TurnService turns,
                                        ToolCallingManager tools,
                                        List<ToolCallbackProvider> providers) {
        ChatClientFactory factory = new ChatClientFactory(model, null, sessions, tools, providers);
        return create(sessions, turns, factory, null, null, repository, null, null, null);
    }

    public static SessionManager create(SessionService sessions, TurnService turns,
                                        ChatClientFactory chatClients, AgentConfigService agentConfigs,
                                        ToolSettingService toolSettings, SessionRepository sessionRepository,
                                        MediaFileService mediaFiles) {
        return create(sessions, turns, chatClients, agentConfigs, toolSettings, sessionRepository,
            mediaFiles, null, null);
    }

    public static SessionManager create(SessionService sessions, TurnService turns,
                                        ChatClientFactory chatClients, AgentConfigService agentConfigs,
                                        ToolSettingService toolSettings, SessionRepository sessionRepository,
                                        MediaFileService mediaFiles, ModelConfigService modelConfigs,
                                        ProviderModelService providerModels) {
        return create(sessions, turns, chatClients, agentConfigs, toolSettings, sessionRepository,
            mediaFiles, modelConfigs, providerModels, null);
    }

    public static SessionManager create(SessionService sessions, TurnService turns,
                                        ChatClientFactory chatClients, AgentConfigService agentConfigs,
                                        ToolSettingService toolSettings, SessionRepository sessionRepository,
                                        MediaFileService mediaFiles, ModelConfigService modelConfigs,
                                        ProviderModelService providerModels,
                                        RuntimeSettingsResolver runtimeSettings) {
        return createInternal(sessions, turns, chatClients, agentConfigs, toolSettings, sessionRepository,
            mediaFiles, modelConfigs, providerModels, runtimeSettings,
            TestWorkspaces.create(Path.of(System.getProperty("java.io.tmpdir"))));
    }

    public static SessionManager createWithWorkspaces(SessionService sessions, TurnService turns,
                                                      ChatClientFactory chatClients,
                                                      ToolSettingService toolSettings,
                                                      MediaFileService mediaFiles,
                                                      SessionRepository sessionRepository,
                                                      RuntimeSettingsResolver runtimeSettings,
                                                      Workspaces workspaces) {
        return createInternal(sessions, turns, chatClients, null, toolSettings, sessionRepository,
            mediaFiles, null, null, runtimeSettings, workspaces);
    }

    @SuppressWarnings("unchecked")
    private static SessionManager createInternal(SessionService sessions, TurnService turns,
                                                 ChatClientFactory chatClients,
                                                 AgentConfigService agentConfigs,
                                                 ToolSettingService toolSettings,
                                                 SessionRepository sessionRepository,
                                                 MediaFileService mediaFiles,
                                                 ModelConfigService modelConfigs,
                                                 ProviderModelService providerModels,
                                                 RuntimeSettingsResolver runtimeSettings,
                                                 Workspaces workspaces) {
        AgentConfigService agents = agentConfigs != null ? agentConfigs : mock(AgentConfigService.class);
        ToolSettingService tools = toolSettings != null ? toolSettings : defaultTools();
        ModelConfigService models = modelConfigs != null ? modelConfigs : mock(ModelConfigService.class);
        ProviderModelService providers = providerModels != null ? providerModels : mock(ProviderModelService.class);
        if (providerModels == null) {
            when(providers.cachedInputModalities(org.mockito.ArgumentMatchers.nullable(Long.class), any()))
                .thenReturn(null);
        }
        MediaFileService files = mediaFiles != null ? mediaFiles : mock(MediaFileService.class);
        if (mediaFiles == null) {
            when(files.validateForModel(any())).thenAnswer(inv -> {
                List<String> ids = inv.getArgument(0);
                return ids == null ? List.of() : ids;
            });
            when(files.validateForModel(any(), anyInt())).thenAnswer(inv -> {
                List<String> ids = inv.getArgument(0);
                return ids == null ? List.of() : ids;
            });
            when(files.describe(any())).thenReturn(List.of());
        }
        RuntimeSettingsResolver settings = runtimeSettings != null
            ? runtimeSettings : memoryRuntimeSettings();
        ToolRegistry registry = new ToolRegistry(List.of(), files);
        return new SessionManager(sessions, sessionRepository, turns, settings, agents, tools,
            models, chatClients, files, providers, workspaces, registry);
    }

    private static ToolSettingService defaultTools() {
        ToolSettingService tools = mock(ToolSettingService.class);
        when(tools.normalizeSessionConfirmations(any())).thenAnswer(inv -> inv.getArgument(0));
        when(tools.effectiveConfirmations(any())).thenAnswer(inv ->
            ((RuntimeSnapshot) inv.getArgument(0)).toolConfirmations());
        when(tools.policyFor(any(), any())).thenAnswer(inv -> {
            RuntimeSnapshot snapshot = inv.getArgument(0);
            List<cn.procsl.ping.boot.ai.permission.PermissionRule> extra = inv.getArgument(1);
            java.util.ArrayList<cn.procsl.ping.boot.ai.permission.PermissionRule> rules =
                new java.util.ArrayList<>(snapshot.permissionRules());
            if (extra != null) rules.addAll(extra);
            return new ToolPermissionPolicy(rules, snapshot.toolConfirmations());
        });
        return tools;
    }

    private static RuntimeSettingsResolver memoryRuntimeSettings() {
        RuntimeSettingsResolver settings = mock(RuntimeSettingsResolver.class);
        Map<String, Map<String, Object>> sessionStore = new ConcurrentHashMap<>();
        when(settings.resolve(anyString())).thenAnswer(inv -> new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(settings.resolve(anyString(), any())).thenAnswer(inv ->
            new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(settings.resolveDefault()).thenReturn(new RuntimeSnapshot(null, null, null, Map.of(), List.of()));
        when(settings.sessionOverrides(anyString())).thenAnswer(inv ->
            Map.copyOf(sessionStore.getOrDefault(inv.getArgument(0), Map.of())));
        when(settings.globalOverrides()).thenReturn(Map.of());
        doAnswer(inv -> {
            String sid = inv.getArgument(0);
            Map<String, Object> map = new ConcurrentHashMap<>(sessionStore.getOrDefault(sid, Map.of()));
            Map<String, Object> values = inv.getArgument(1);
            if (values != null) map.putAll(values);
            List<String> clear = inv.getArgument(2);
            if (clear != null) clear.forEach(map::remove);
            sessionStore.put(sid, map);
            return null;
        }).when(settings).writeSession(anyString(), any(), any());
        doAnswer(inv -> {
            sessionStore.remove(inv.getArgument(0));
            return null;
        }).when(settings).clearSession(anyString());
        return settings;
    }

    public static List<MessageView> enqueue(SessionManager manager, String sessionId, String text,
                                            String delivery, boolean first) {
        SessionManager.Delivery mode = SessionInbox.DELIVERY_STEER.equals(delivery)
            ? SessionManager.Delivery.STEER : SessionManager.Delivery.QUEUE;
        manager.send(sessionId, new SessionManager.SendCommand(text, List.of(), List.of(),
            mode, first, null, null, List.of()));
        return manager.messages(sessionId, MessageScope.PENDING);
    }

    public static List<MessageView> inboxAction(SessionManager manager, String sessionId, String itemId,
                                                String action, List<String> orderedIds) {
        QueueChange change = switch (action) {
            case "reorder" -> QueueChange.reorder(orderedIds);
            case "remove", "undo" -> QueueChange.remove(itemId);
            case "to_queue", "retry" -> QueueChange.status(itemId, "queued");
            case "steer_now" -> QueueChange.status(itemId, "steer");
            default -> throw new IllegalArgumentException("测试未知队列操作: " + action);
        };
        manager.changeQueue(sessionId, change);
        return manager.messages(sessionId, MessageScope.PENDING);
    }
}
