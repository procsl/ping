package cn.procsl.ping.boot.ai.config;
import cn.procsl.ping.boot.ai.turn.ToolDecision;

import cn.procsl.ping.boot.ai.api.AgentChannel;
import cn.procsl.ping.boot.ai.api.SettingsChannel;
import cn.procsl.ping.boot.ai.tool.builtin.FileSearchTool;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.tool.builtin.ReadTool;
import cn.procsl.ping.boot.ai.tool.builtin.ShellTool;
import cn.procsl.ping.boot.ai.tool.builtin.WriteTool;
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

    static class RuntimeHintsConfiguration implements RuntimeHintsRegistrar {

        @Override
        public void registerHints(RuntimeHints hints, ClassLoader classLoader) {
            for (Class<?> toolType : new Class<?>[]{
                ReadTool.class, WriteTool.class, ShellTool.class, FileSearchTool.class}) {
                hints.reflection().registerType(toolType,
                    MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INTROSPECT_PUBLIC_METHODS);
            }
            hints.reflection().registerType(PlainTextToolResultConverter.class,
                MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS);
            hints.reflection().registerType(AgentChannel.class,
                MemberCategory.INVOKE_PUBLIC_METHODS);
            for (Class<?> dto : new Class<?>[]{
                AgentChannel.ChatRequest.class, AgentChannel.DecisionRequest.class,
                AgentChannel.ResumeRequest.class, ToolDecision.class,
                cn.procsl.ping.boot.ai.api.RunRequest.class,
                cn.procsl.ping.boot.ai.api.RunRequest.PermissionRuleInput.class,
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
