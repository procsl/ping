package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.setting.Settings;
import cn.procsl.ping.boot.setting.SettingsFactory;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

@Service("agentWorkspaces")
public class Workspaces {

    public static final String SESSION_WORKSPACE_KEY = "workspace.id";

    private final Settings settings;
    private final String builtinLocalRoot;
    private final Ripgrep ripgrep;
    private final WorkspaceCatalog catalog;
    private final SshConnections connections;

    public Workspaces(SettingsFactory settingsFactory,
                      @Value("${ping.ai.workspace-root:..}") String builtinLocalRoot,
                      @Value("${ping.ai.ripgrep:}") String ripgrepPath) {
        this.settings = settingsFactory.open("ai");
        this.builtinLocalRoot = Path.of(builtinLocalRoot == null || builtinLocalRoot.isBlank()
            ? ".." : builtinLocalRoot).toAbsolutePath().normalize().toString();
        this.ripgrep = new Ripgrep(ripgrepPath);
        this.catalog = new WorkspaceCatalog(settings, this.builtinLocalRoot);
        this.connections = new SshConnections(catalog::snapshot);
    }

    @PostConstruct
    public void initialize() {
        settings.registerDefinitions(catalog.definitionSeeds().stream()
            .map(s -> new Settings.DefinitionSeed(s.key(), s.valueType(), s.description(), s.defaultValue()))
            .toList());
    }

    @PreDestroy
    public void close() {
        connections.closeAll();
    }

    public Workspace open(String workspaceId) {
        WorkspaceCatalog.Snapshot snapshot = catalog.snapshot();
        String target = workspaceId == null || workspaceId.isBlank()
            ? catalog.effectiveDefaultId(snapshot) : workspaceId.trim();
        Workspaces.WorkspaceItem item = snapshot.workspaces().stream()
            .filter(w -> w.id().equals(target))
            .findFirst()
            .orElseThrow(() -> new ServiceException(404, "WORKSPACE_NOT_FOUND", "工作区不存在: " + target));
        return buildWorkspace(item, snapshot);
    }

    public Workspace openDefault() {
        return open(null);
    }

    public CatalogView catalog() {
        return catalog.view(catalog.snapshot());
    }

    public CatalogView saveProxies(List<ProxyProfileInput> items) {
        catalog.writeProxies(items);
        return catalog();
    }

    public CatalogView saveSshProfiles(List<SshProfileInput> items) {
        catalog.writeSsh(items);
        return catalog();
    }

    public CatalogView saveDefinitions(List<WorkspaceItem> items, String defaultId) {
        catalog.writeWorkspaces(items, defaultId);
        return catalog();
    }

    public TestResult test(TestRequest request) {
        long started = System.nanoTime();
        if (request == null || request.kind() == null) {
            return new TestResult(false, "测试类型不能为空", 0);
        }
        try {
            WorkspaceCatalog.Snapshot snapshot = catalog.snapshot();
            String message;
            switch (request.kind()) {
                case "proxy" -> {
                    WorkspaceCatalog.ProxyProfile proxy = request.proxy() != null
                        ? catalog.draftProxy(request.proxy())
                        : snapshot.proxies().get(request.id());
                    if (proxy == null) throw new ServiceException(404, "WORKSPACE_NOT_FOUND", "代理配置不存在");
                    connections.testProxy(proxy);
                    message = "代理服务器连接成功";
                }
                case "ssh" -> {
                    WorkspaceCatalog.SshProfile ssh = request.ssh() != null
                        ? catalog.draftSsh(request.ssh(), snapshot.proxies())
                        : snapshot.sshProfiles().get(request.id());
                    if (ssh == null) throw new ServiceException(404, "WORKSPACE_NOT_FOUND", "SSH 配置不存在");
                    connections.testSsh(ssh);
                    message = "SSH 连接与认证成功";
                }
                case "workspace" -> {
                    Workspace ws = resolveWorkspaceForTest(request, snapshot);
                    Workspace.Stat stat = ws.stat(null);
                    if (!stat.exists() || !stat.directory()) {
                        throw new ServiceException(400, "WORKSPACE_DIR_INVALID", "工作区根目录不存在或不是目录: " + ws.displayRoot());
                    }
                    ws.list(null);
                    message = "工作区根目录可访问: " + ws.displayRoot();
                }
                default -> throw new ServiceException(400, "INVALID_ARGUMENT", "测试 kind 只支持 proxy、ssh 或 workspace");
            }
            return new TestResult(true, message, elapsedMs(started));
        } catch (RuntimeException error) {
            return new TestResult(false, error.getMessage() == null ? "测试失败" : error.getMessage(), elapsedMs(started));
        }
    }

    private Workspace resolveWorkspaceForTest(TestRequest request, WorkspaceCatalog.Snapshot snapshot) {
        if (request.workspace() != null) {
            Workspaces.WorkspaceItem item = catalog.draftWorkspace(request.workspace(), snapshot.sshProfiles());
            return buildWorkspace(item, snapshot);
        }
        String id = request.id() == null || request.id().isBlank()
            ? catalog.effectiveDefaultId(snapshot) : request.id();
        Workspaces.WorkspaceItem item = snapshot.workspaces().stream()
            .filter(w -> w.id().equals(id)).findFirst()
            .orElseThrow(() -> new ServiceException(404, "WORKSPACE_NOT_FOUND", "工作区不存在: " + id));
        return buildWorkspace(item, snapshot);
    }

    private Workspace buildWorkspace(WorkspaceItem item, WorkspaceCatalog.Snapshot snapshot) {
        switch (item.type()) {
            case "local" -> {
                LocalBackend.Config config = LocalBackend.configOf(item.config());
                WorkspacePaths paths = WorkspacePaths.local(Path.of(config.root()));
                return new Workspace(item.id(), item.name(), "local", paths.full(""), paths.displayRoot(),
                    new LocalBackend(paths.rootPath(), ripgrep), paths);
            }
            case "ssh" -> {
                SshBackend.Config config = SshBackend.configOf(item.config());
                WorkspaceCatalog.SshProfile ssh = snapshot.sshProfiles().get(config.sshId());
                if (ssh == null) {
                    throw new ServiceException(400, "WORKSPACE_INVALID", "工作区引用的 SSH 不存在: " + config.sshId());
                }
                SshBackend backend = new SshBackend(config.root(), ssh, connections);
                WorkspacePaths paths = WorkspacePaths.posix(config.root());
                return new Workspace(item.id(), item.name(), "ssh", backend.projectKey(), config.root(), backend, paths);
            }
            default -> throw new ServiceException(400, "WORKSPACE_TYPE_UNSUPPORTED",
                "不支持的工作区后端类型: " + item.type());
        }
    }

    private static long elapsedMs(long started) {
        return (System.nanoTime() - started) / 1_000_000;
    }

    public record WorkspaceItem(String id, String name, String type, Map<String, Object> config) {
        public WorkspaceItem {
            config = config == null ? Map.of() : java.util.Collections.unmodifiableMap(new java.util.LinkedHashMap<>(config));
        }
    }

    public record ProxyProfileInput(String id, String name, String type, String host, Integer port,
                                    String username, String password) {
    }

    public record ProxyProfileView(String id, String name, String type, String host, int port,
                                   String username, boolean hasPassword) {
    }

    public record SshProfileInput(String id, String name, String host, Integer port, String username,
                                  String authType, String password, String privateKeyPath,
                                  String certificatePath, String keyPassphrase, String proxyId,
                                  String jumpSshId, String hostKeyChecking, String knownHostsPath,
                                  String hostKeyFingerprint, Boolean allowShell, Integer connectTimeoutMs) {
    }

    public record SshProfileView(String id, String name, String host, int port, String username,
                                 String authType, String privateKeyPath, String certificatePath,
                                 String proxyId, String jumpSshId, String hostKeyChecking,
                                 String knownHostsPath, String hostKeyFingerprint, boolean allowShell,
                                 int connectTimeoutMs, boolean hasPassword, boolean hasKeyPassphrase) {
    }

    public record CatalogView(List<WorkspaceItem> items, String defaultId,
                              List<SshProfileView> sshProfiles, List<ProxyProfileView> proxies) {
    }

    public record SaveProxiesRequest(List<ProxyProfileInput> items) {
    }

    public record SaveSshProfilesRequest(List<SshProfileInput> items) {
    }

    public record SaveWorkspacesRequest(List<WorkspaceItem> items, String defaultId) {
    }

    public record TestRequest(String kind, String id, SshProfileInput ssh, ProxyProfileInput proxy,
                              WorkspaceItem workspace) {
    }

    public record TestResult(boolean success, String message, long latencyMs) {
    }
}
