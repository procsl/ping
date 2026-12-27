package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.api.AgentChannel;
import cn.procsl.ping.boot.ai.api.RunChannel;
import cn.procsl.ping.boot.ai.api.RunRequest;
import cn.procsl.ping.boot.ai.api.SettingsChannel;
import cn.procsl.ping.boot.ai.api.dto.SessionDtos;
import cn.procsl.ping.boot.ai.session.FileAttachmentView;
import cn.procsl.ping.boot.ai.session.MessagePartView;
import cn.procsl.ping.boot.ai.session.MessageView;
import cn.procsl.ping.boot.ai.session.SessionPage;
import cn.procsl.ping.boot.ai.session.SessionView;
import cn.procsl.ping.boot.ai.session.ToolCallView;
import cn.procsl.ping.boot.ai.session.ToolResultView;
import cn.procsl.ping.boot.ai.session.UsageView;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.tool.builtin.EditTool;
import cn.procsl.ping.boot.ai.tool.builtin.FileSearchTool;
import cn.procsl.ping.boot.ai.tool.builtin.ReadTool;
import cn.procsl.ping.boot.ai.tool.builtin.ShellTool;
import cn.procsl.ping.boot.ai.tool.builtin.WriteTool;
import cn.procsl.ping.boot.ai.turn.ToolDecision;
import cn.procsl.ping.boot.setting.Settings;
import cn.procsl.ping.boot.setting.SettingsController;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(AotConfiguration.RuntimeHintsConfiguration.class)
public class AotConfiguration {

    public static class RuntimeHintsConfiguration implements RuntimeHintsRegistrar {

        @Override
        public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
            for (Class<?> toolType : new Class<?>[]{
                ReadTool.class, WriteTool.class, EditTool.class, ShellTool.class, FileSearchTool.class}) {
                hints.reflection().registerType(toolType,
                    MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INTROSPECT_PUBLIC_METHODS);
            }
            hints.reflection().registerType(PlainTextToolResultConverter.class,
                MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
            for (Class<?> adapter : new Class<?>[]{
                AgentChannel.class, RunChannel.class, SettingsChannel.class}) {
                hints.reflection().registerType(adapter,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INTROSPECT_PUBLIC_METHODS);
            }
            for (Class<?> dto : new Class<?>[]{
                SessionDtos.CreateSessionRequest.class, SessionDtos.MessageOrderRequest.class,
                SessionDtos.MessageStatusRequest.class, SessionDtos.PermissionRuleInput.class,
                SessionDtos.ChatRequest.class, SessionDtos.DecisionRequest.class,
                SessionView.class, SessionPage.class, MessageView.class,
                MessagePartView.class, UsageView.class, ToolCallView.class,
                ToolResultView.class, FileAttachmentView.class,
                ToolDecision.class, RunRequest.class, RunRequest.PermissionRuleInput.class,
                cn.procsl.ping.boot.ai.stream.StreamEvent.class,
                Settings.ScopeRef.class, Settings.Write.class, Settings.ResolvedView.class,
                Settings.ValuesView.class, Settings.ScopeView.class,
                Settings.DefinitionView.class, Settings.ScopeSeed.class,
                Settings.DefinitionSeed.class, Settings.Change.class,
                SettingsController.ValueRequest.class, SettingsController.PatchRequest.class,
                SettingsChannel.ResolveRequest.class, SettingsChannel.ScopeIdRequest.class,
                SettingsChannel.WriteRequest.class, SettingsChannel.ValueRequest.class}) {
                hints.reflection().registerType(dto,
                    MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INTROSPECT_PUBLIC_METHODS);
            }
        }
    }
}
