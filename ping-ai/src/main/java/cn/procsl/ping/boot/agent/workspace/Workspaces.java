package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.setting.service.Settings;
import cn.procsl.ping.boot.setting.service.SettingsFactory;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

@Service("agentWorkspaces")
public class Workspaces {

    private final Settings settings;
    private final String builtinLocalRoot;
    private final Ripgrep ripgrep;
    private final WorkspaceCatalog catalog;
    private final SshConnections connections;

    public Workspaces(SettingsFactory settingsFactory,
                      @Value("${ping.ai.workspace-root:..}") String builtinLocalRoot,
                      @Value("${ping.ai.ripgrep:}") String ripgrepPath) {
        this.settings = settingsFactory.open(WorkspaceCatalog.NAMESPACE);
        this.builtinLocalRoot = Path.of(builtinLocalRoot == null || builtinLocalRoot.isBlank()
            ? ".." : builtinLocalRoot).toAbsolutePath().normalize().toString();
        this.ripgrep = new Ripgrep(ripgrepPath);
        this.catalog = new WorkspaceCatalog(this.settings, this.builtinLocalRoot);
        this.connections = new SshConnections(this.catalog::snapshot);
    }

    @PostConstruct
    public void initialize() {
        this.settings.registerDefinitions(this.catalog.definitionSeeds().stream()
            .map(s -> new Settings.DefinitionSeed(s.key(), s.valueType(), s.description(), s.defaultValue()))
            .toList());
    }

    @PreDestroy
    public void close() {
        this.connections.closeAll();
    }

    public Workspace open(String workspaceId) {
        WorkspaceCatalog.Snapshot snapshot = this.catalog.snapshot();
        String target = workspaceId == null || workspaceId.isBlank()
            ? this.catalog.effectiveDefaultId(snapshot) : workspaceId.trim();
        WorkspaceItem item = snapshot.workspaces().stream()
            .filter(w -> w.id().equals(target))
            .findFirst()
            .orElseThrow(() -> new ServiceException(404, "WORKSPACE_NOT_FOUND", "工作区不存在: " + target));
        return this.buildWorkspace(item, snapshot);
    }

    public Workspace openDefault() {
        return this.open(null);
    }

    private Workspace buildWorkspace(WorkspaceItem item, WorkspaceCatalog.Snapshot snapshot) {
        return switch (item.type()) {
            case "local" -> {
                LocalBackend.Config config = LocalBackend.configOf(item.config());
                WorkspacePaths paths = WorkspacePaths.local(Path.of(config.root()));
                yield new Workspace(item.id(), item.name(), "local", paths.full(""), paths.displayRoot(),
                    new LocalBackend(paths.rootPath(), this.ripgrep), paths);
            }
            case "ssh" -> {
                SshBackend.Config config = SshBackend.configOf(item.config());
                WorkspaceCatalog.SshProfile ssh = snapshot.sshProfiles().get(config.sshId());
                if (ssh == null) {
                    throw new ServiceException(400, "WORKSPACE_INVALID", "工作区引用的 SSH 不存在: " + config.sshId());
                }
                SshBackend backend = new SshBackend(config.root(), ssh, this.connections);
                WorkspacePaths paths = WorkspacePaths.posix(config.root());
                yield new Workspace(item.id(), item.name(), "ssh", backend.projectKey(), config.root(), backend, paths);
            }
            default -> throw new ServiceException(400, "WORKSPACE_TYPE_UNSUPPORTED",
                "不支持的工作区后端类型: " + item.type());
        };
    }

    public record WorkspaceItem(String id, String name, String type, Map<String, Object> config) {
        public WorkspaceItem {
            config = config == null ? Map.of()
                : Collections.unmodifiableMap(new LinkedHashMap<>(config));
        }
    }
}
