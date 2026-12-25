package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.api.AgentChannel;
import cn.procsl.ping.boot.ai.core.FileSearchTool;
import cn.procsl.ping.boot.ai.core.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.core.ReadTool;
import cn.procsl.ping.boot.ai.core.SessionManager;
import cn.procsl.ping.boot.ai.core.ShellTool;
import cn.procsl.ping.boot.ai.core.WriteTool;
import org.springframework.aot.hint.MemberCategory;
import org.springframework.aot.hint.RuntimeHints;
import org.springframework.aot.hint.RuntimeHintsRegistrar;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.ImportRuntimeHints;

@Configuration(proxyBeanMethods = false)
@ImportRuntimeHints(AiAotConfiguration.AiRuntimeHints.class)
public class AiAotConfiguration {

    static class AiRuntimeHints implements RuntimeHintsRegistrar {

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
                AgentChannel.ResumeRequest.class, SessionManager.ToolDecision.class}) {
                hints.reflection().registerType(dto,
                    MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INTROSPECT_PUBLIC_METHODS);
            }
        }
    }
}
