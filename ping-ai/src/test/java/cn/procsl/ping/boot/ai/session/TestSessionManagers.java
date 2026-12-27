package cn.procsl.ping.boot.ai.session;

import cn.procsl.ping.boot.ai.agent.AgentConfigService;
import cn.procsl.ping.boot.ai.media.MediaFileService;
import cn.procsl.ping.boot.ai.model.ChatClientFactory;
import cn.procsl.ping.boot.ai.model.ModelConfigService;
import cn.procsl.ping.boot.ai.model.ProviderModelService;
import cn.procsl.ping.boot.ai.permission.PermissionRuleService;
import cn.procsl.ping.boot.ai.runtime.RuntimeSettingsResolver;
import cn.procsl.ping.boot.ai.tool.ToolSettingService;
import cn.procsl.ping.boot.ai.turn.ConversationService;
import org.springaicommunity.session.turn.TurnService;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.session.SessionRepository;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Iterator;
import java.util.List;
import java.util.function.Supplier;

public final class TestSessionManagers {

    private TestSessionManagers() {
    }

    public static SessionManager create(ChatModel model,
                                        org.springframework.ai.session.SessionService sessions,
                                        TurnService turns, ToolCallingManager tools,
                                        List<ToolCallbackProvider> providers) {
        ChatClientFactory factory = new ChatClientFactory(model, null, sessions, tools, providers);
        return assemble(sessions, turns, factory, null, null, null, null, null, null, null, null);
    }

    public static SessionManager create(org.springframework.ai.session.SessionService sessions,
                                        TurnService turns, ChatClientFactory chatClients,
                                        AgentConfigService agentConfigs,
                                        ToolSettingService toolSettings,
                                        SessionRepository sessionRepository,
                                        MediaFileService mediaFiles) {
        return assemble(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, mediaFiles, null, null, null, null);
    }

    public static SessionManager create(org.springframework.ai.session.SessionService sessions,
                                        TurnService turns, ChatClientFactory chatClients,
                                        AgentConfigService agentConfigs,
                                        ToolSettingService toolSettings,
                                        SessionRepository sessionRepository,
                                        MediaFileService mediaFiles,
                                        ModelConfigService modelConfigs,
                                        ProviderModelService providerModels) {
        return assemble(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, mediaFiles, modelConfigs, providerModels, null, null);
    }

    public static SessionManager create(org.springframework.ai.session.SessionService sessions,
                                        TurnService turns, ChatClientFactory chatClients,
                                        AgentConfigService agentConfigs,
                                        ToolSettingService toolSettings,
                                        SessionRepository sessionRepository,
                                        MediaFileService mediaFiles,
                                        ModelConfigService modelConfigs,
                                        ProviderModelService providerModels,
                                        PermissionRuleService permissionRules,
                                        RuntimeSettingsResolver runtimeSettings) {
        return assemble(sessions, turns, chatClients, agentConfigs, toolSettings,
            sessionRepository, mediaFiles, modelConfigs, providerModels,
            permissionRules, runtimeSettings);
    }

    private static SessionManager assemble(
            org.springframework.ai.session.SessionService sessions, TurnService turns,
            ChatClientFactory chatClients, AgentConfigService agentConfigs,
            ToolSettingService toolSettings, SessionRepository sessionRepository,
            MediaFileService mediaFiles, ModelConfigService modelConfigs,
            ProviderModelService providerModels, PermissionRuleService permissionRules,
            RuntimeSettingsResolver runtimeSettings) {
        SessionLifecycleService lifecycle = new SessionLifecycleService(sessions, sessionRepository, turns);
        SessionConfigService config = new SessionConfigService(lifecycle, runtimeSettings,
            agentConfigs, toolSettings, permissionRules, modelConfigs);
        SessionHistoryService history = new SessionHistoryService(lifecycle);
        InboxItemCodec codec = new InboxItemCodec();
        InboxStore store = new SessionEventInboxStore(sessions, codec);
        ConversationService[] conversationRef = new ConversationService[1];
        ObjectProvider<ConversationService> provider = providerOf(() -> conversationRef[0]);
        InboxService inbox = new InboxService(lifecycle, sessions, turns, mediaFiles,
            store, codec, provider);
        ConversationService conversation = new ConversationService(lifecycle, config,
            inbox, sessions, turns, chatClients, mediaFiles, modelConfigs, providerModels);
        conversationRef[0] = conversation;
        SessionQueryService query = new SessionQueryService(
            lifecycle, config, history, inbox, conversation, mediaFiles);
        SessionSendService send = new SessionSendService(conversation, inbox);
        return new SessionManager(lifecycle, config, history, inbox, conversation, query, send);
    }

    public static <T> ObjectProvider<T> providerOf(Supplier<T> supplier) {
        return new ObjectProvider<>() {
            @Override
            public T getObject() {
                return supplier.get();
            }

            @Override
            public T getObject(Object... args) {
                return supplier.get();
            }

            @Override
            public T getIfAvailable() {
                return supplier.get();
            }

            @Override
            public T getIfUnique() {
                return supplier.get();
            }

            @Override
            public Iterator<T> iterator() {
                T value = supplier.get();
                return value == null ? java.util.Collections.emptyIterator()
                    : List.of(value).iterator();
            }
        };
    }
}
