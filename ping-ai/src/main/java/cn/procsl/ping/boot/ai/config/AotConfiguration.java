package cn.procsl.ping.boot.ai.config;

import cn.procsl.ping.boot.ai.api.AgentChannel;
import cn.procsl.ping.boot.ai.api.SettingsChannel;
import cn.procsl.ping.boot.ai.api.WorkspaceChannel;
import cn.procsl.ping.boot.ai.permission.PermissionRule;
import cn.procsl.ping.boot.ai.session.command.Approval;
import cn.procsl.ping.boot.ai.session.command.Cancel;
import cn.procsl.ping.boot.ai.session.command.Configure;
import cn.procsl.ping.boot.ai.session.command.Message;
import cn.procsl.ping.boot.ai.session.command.SessionSpec;
import cn.procsl.ping.boot.ai.session.command.ToolDecision;
import cn.procsl.ping.boot.ai.session.output.HistoryPage;
import cn.procsl.ping.boot.ai.session.output.PendingApproval;
import cn.procsl.ping.boot.ai.session.output.SessionPage;
import cn.procsl.ping.boot.ai.session.output.SessionSnapshot;
import cn.procsl.ping.boot.ai.session.output.SessionState;
import cn.procsl.ping.boot.ai.session.output.SubmissionAck;
import cn.procsl.ping.boot.ai.session.output.TimelineEvent;
import cn.procsl.ping.boot.ai.tool.PlainTextToolResultConverter;
import cn.procsl.ping.boot.ai.tool.EditTool;
import cn.procsl.ping.boot.ai.tool.FileSearchTool;
import cn.procsl.ping.boot.ai.tool.ReadTool;
import cn.procsl.ping.boot.ai.tool.ShellTool;
import cn.procsl.ping.boot.ai.tool.WriteTool;
import cn.procsl.ping.boot.ai.workspace.Workspaces;
import cn.procsl.ping.boot.setting.Settings;
import cn.procsl.ping.boot.setting.api.SettingsController;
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
                AgentChannel.class, SettingsChannel.class, WorkspaceChannel.class}) {
                hints.reflection().registerType(adapter,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INTROSPECT_PUBLIC_METHODS);
            }
            for (Class<?> dto : new Class<?>[]{
                SessionSpec.class, SessionSpec.Origin.class,
                Message.class, Approval.class, Cancel.class, Configure.class, ToolDecision.class,
                PermissionRule.class,
                SessionSnapshot.class, SessionSnapshot.Metadata.class, SessionSnapshot.Config.class,
                SessionState.class, SessionState.QueueSnapshot.class, SessionState.QueueItem.class,
                PendingApproval.class, PendingApproval.Call.class,
                TimelineEvent.class, TimelineEvent.MessageBody.class, TimelineEvent.ToolCallItem.class,
                TimelineEvent.ToolResultItem.class, TimelineEvent.StatusBody.class,
                TimelineEvent.DecisionBody.class, TimelineEvent.ConfigBody.class,
                TimelineEvent.QueueBody.class, TimelineEvent.DeltaBody.class,
                TimelineEvent.ErrorBody.class, TimelineEvent.UsageBody.class,
                SessionPage.class, HistoryPage.class, SubmissionAck.class,
                Settings.ScopeRef.class, Settings.Write.class, Settings.ResolvedView.class,
                Settings.ValuesView.class, Settings.ScopeView.class,
                Settings.DefinitionView.class, Settings.ScopeSeed.class,
                Settings.DefinitionSeed.class, Settings.Change.class,
                SettingsController.ValueRequest.class, SettingsController.PatchRequest.class,
                SettingsChannel.ResolveRequest.class, SettingsChannel.ScopeIdRequest.class,
                SettingsChannel.WriteRequest.class, SettingsChannel.ValueRequest.class,
                Workspaces.WorkspaceItem.class, Workspaces.CatalogView.class,
                Workspaces.SshProfileInput.class, Workspaces.SshProfileView.class,
                Workspaces.ProxyProfileInput.class, Workspaces.ProxyProfileView.class,
                Workspaces.SaveProxiesRequest.class, Workspaces.SaveSshProfilesRequest.class,
                Workspaces.SaveWorkspacesRequest.class, Workspaces.TestRequest.class,
                Workspaces.TestResult.class}) {
                hints.reflection().registerType(dto,
                    MemberCategory.INVOKE_PUBLIC_CONSTRUCTORS,
                    MemberCategory.INVOKE_PUBLIC_METHODS,
                    MemberCategory.INTROSPECT_PUBLIC_METHODS);
            }
        }
    }
}
