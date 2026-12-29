package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.agent.workspace.Workspaces.CatalogView;
import cn.procsl.ping.boot.agent.workspace.Workspaces.ProxyProfileInput;
import cn.procsl.ping.boot.agent.workspace.Workspaces.ProxyProfileView;
import cn.procsl.ping.boot.agent.workspace.Workspaces.SshProfileInput;
import cn.procsl.ping.boot.agent.workspace.Workspaces.SshProfileView;
import cn.procsl.ping.boot.agent.workspace.Workspaces.WorkspaceItem;
import cn.procsl.ping.boot.setting.Settings;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

final class WorkspaceCatalog {

    static final String NAMESPACE = "ai";
    static final String GLOBAL_SCOPE = "global";
    static final String SSH_PROXIES = "ssh.proxies";
    static final String SSH_CONFIGS = "ssh.configs";
    static final String WORKSPACE_ITEMS = "workspaces.items";
    static final String DEFAULT_WORKSPACE = "workspace.default_id";
    static final String SESSION_WORKSPACE = "workspace.id";
    static final String BUILTIN_DEFAULT_ID = "local-default";

    private static final Pattern ID_PATTERN = Pattern.compile("^[a-z][a-z0-9_-]*$");


    private final Settings settings;
    private final String builtinLocalRoot;

    WorkspaceCatalog(Settings settings, String builtinLocalRoot) {
        this.settings = Objects.requireNonNull(settings, "settings 不能为空");
        this.builtinLocalRoot = Path.of(builtinLocalRoot).toAbsolutePath().normalize().toString();
    }

    List<SettingSeed> definitionSeeds() {
        return List.of(
            new SettingSeed(SSH_PROXIES, "json", "SSH 代理配置列表（http CONNECT 或 socks5）", List.of()),
            new SettingSeed(SSH_CONFIGS, "json", "SSH 连接配置列表（认证、Host Key、代理与跳板）", List.of()),
            new SettingSeed(WORKSPACE_ITEMS, "json", "工作区定义列表（local 本地目录或 ssh 远端目录）", List.of()),
            new SettingSeed(DEFAULT_WORKSPACE, "string", "新会话默认工作区 ID，未设置时使用第一个工作区", null),
            new SettingSeed(SESSION_WORKSPACE, "string", "会话绑定的固定工作区 ID", null));
    }

    record SettingSeed(String key, String valueType, String description, Object defaultValue) {
    }

    void writeProxies(List<ProxyProfileInput> inputs) {
        List<Map<String, Object>> rawOld = rawList(SSH_PROXIES);
        Map<String, Map<String, Object>> oldById = indexRaw(rawOld);
        List<Map<String, Object>> stored = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (ProxyProfileInput input : safe(inputs)) {
            Map<String, Object> row = buildProxyRow(input, oldById.get(input == null ? null : input.id()));
            require(ids.add(string(row.get("id"))), "代理 id 重复: " + row.get("id"));
            stored.add(row);
        }
        Set<String> removed = new HashSet<>(oldById.keySet());
        removed.removeAll(ids);
        for (SshProfile profile : snapshot().sshProfiles().values()) {
            require(profile.proxyId() == null || !removed.contains(profile.proxyId()),
                "代理仍被 SSH 配置引用，无法删除: " + profile.proxyId());
        }
        writeGlobal(Map.of(SSH_PROXIES, stored), List.of());
    }

    void writeSsh(List<SshProfileInput> inputs) {
        Map<String, Map<String, Object>> oldById = indexRaw(rawList(SSH_CONFIGS));
        Snapshot current = snapshot();
        List<Map<String, Object>> stored = new ArrayList<>();
        List<SshProfile> parsed = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (SshProfileInput input : safe(inputs)) {
            Map<String, Object> row = buildSshRow(input, oldById.get(input == null ? null : input.id()));
            require(ids.add(string(row.get("id"))), "SSH id 重复: " + row.get("id"));
            stored.add(row);
            parsed.add(parseSsh(row));
        }
        for (SshProfile profile : parsed) {
            require(profile.proxyId() == null || current.proxies().containsKey(profile.proxyId()),
                "SSH 引用的代理不存在: " + profile.proxyId());
        }
        validateChain(parsed);
        Set<String> removed = new HashSet<>(oldById.keySet());
        removed.removeAll(ids);
        for (WorkspaceItem item : storedWorkspaces()) {
            if ("ssh".equals(item.type())) {
                String sshId = string(item.config().get("ssh_id"));
                require(sshId == null || !removed.contains(sshId),
                    "SSH 配置仍被工作区引用，无法删除: " + sshId);
            }
        }
        writeGlobal(Map.of(SSH_CONFIGS, stored), List.of());
    }

    void writeWorkspaces(List<WorkspaceItem> inputs, String defaultId) {
        List<WorkspaceItem> items = inputs == null ? List.of() : inputs;
        Map<String, SshProfile> ssh = snapshot().sshProfiles();
        List<Map<String, Object>> stored = new ArrayList<>();
        Set<String> ids = new HashSet<>();
        for (WorkspaceItem input : items) {
            Map<String, Object> row = buildWorkspaceRow(input, ssh);
            require(ids.add(string(row.get("id"))), "工作区 id 重复: " + row.get("id"));
            stored.add(row);
        }
        Map<String, Object> values = new LinkedHashMap<>();
        List<String> clear = new ArrayList<>();
        values.put(WORKSPACE_ITEMS, stored);
        String normalizedDefault = emptyToNull(defaultId);
        if (normalizedDefault != null) {
            require(ids.contains(normalizedDefault) || BUILTIN_DEFAULT_ID.equals(normalizedDefault),
                "默认工作区不存在: " + normalizedDefault);
            values.put(DEFAULT_WORKSPACE, normalizedDefault);
        } else {
            clear.add(DEFAULT_WORKSPACE);
        }
        writeGlobal(values, clear);
    }

    ProxyProfile draftProxy(ProxyProfileInput input) {
        Map<String, Map<String, Object>> old = indexRaw(rawList(SSH_PROXIES));
        return parseProxy(buildProxyRow(input, input == null ? null : old.get(input.id())));
    }

    SshProfile draftSsh(SshProfileInput input, Map<String, ProxyProfile> knownProxies) {
        Map<String, Map<String, Object>> old = indexRaw(rawList(SSH_CONFIGS));
        Map<String, Object> row = buildSshRow(input, input == null ? null : old.get(input.id()));
        SshProfile parsed = parseSsh(row);
        require(parsed.proxyId() == null || knownProxies.containsKey(parsed.proxyId()),
            "SSH 引用的代理不存在: " + parsed.proxyId());
        if (parsed.jumpSshId() != null) {
            SshProfile jump = snapshot().sshProfiles().get(parsed.jumpSshId());
            require(jump != null, "SSH 跳板不存在: " + parsed.jumpSshId());
        }
        return parsed;
    }

    WorkspaceItem draftWorkspace(WorkspaceItem input, Map<String, SshProfile> knownSsh) {
        return parseItemRow(buildWorkspaceRow(input, knownSsh));
    }

    private static Map<String, Object> buildProxyRow(ProxyProfileInput input, Map<String, Object> old) {
        require(input != null, "代理配置不能为空");
        String id = requireId(input.id(), "代理 id");
        String type = input.type() == null ? "" : input.type().trim().toLowerCase(Locale.ROOT);
        require(type.equals("http") || type.equals("socks5"), "代理 type 只支持 http 或 socks5: " + id);
        String host = requiredText(input.host(), "代理 host 不能为空: " + id);
        int port = port(input.port(), 8080, "代理 port");
        String username = emptyToNull(input.username());
        String password = secret(input.password(), old == null ? null : string(old.get("password")));
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("name", textOrDefault(input.name(), id));
        row.put("type", type);
        row.put("host", host);
        row.put("port", port);
        row.put("username", username);
        row.put("password", password);
        return row;
    }

    private static Map<String, Object> buildSshRow(SshProfileInput input, Map<String, Object> old) {
        require(input != null, "SSH 配置不能为空");
        String id = requireId(input.id(), "SSH id");
        String host = requiredText(input.host(), "SSH host 不能为空: " + id);
        String username = requiredText(input.username(), "SSH username 不能为空: " + id);
        int port = port(input.port(), 22, "SSH port");
        String authType = input.authType() == null ? "" : input.authType().trim().toLowerCase(Locale.ROOT);
        require(authType.equals("password") || authType.equals("private_key"),
            "auth_type 只支持 password 或 private_key: " + id);
        String password = secret(input.password(), old == null ? null : string(old.get("password")));
        String passphrase = secret(input.keyPassphrase(), old == null ? null : string(old.get("key_passphrase")));
        String privateKeyPath = emptyToNull(input.privateKeyPath());
        String certificatePath = emptyToNull(input.certificatePath());
        if (authType.equals("password")) {
            require(password != null && !password.isBlank(), "密码认证必须配置密码: " + id);
            privateKeyPath = null;
            certificatePath = null;
            passphrase = null;
        } else {
            require(privateKeyPath != null, "私钥认证必须配置 private_key_path: " + id);
            password = null;
        }
        String proxyId = emptyToNull(input.proxyId());
        String jumpSshId = emptyToNull(input.jumpSshId());
        require(proxyId == null || jumpSshId == null, "proxy_id 与 jump_ssh_id 不能同时设置: " + id);
        String checking = input.hostKeyChecking() == null || input.hostKeyChecking().isBlank()
            ? "strict" : input.hostKeyChecking().trim().toLowerCase(Locale.ROOT);
        require(checking.equals("strict") || checking.equals("accept_new"),
            "host_key_checking 只支持 strict 或 accept_new: " + id);
        boolean allowShell = input.allowShell() == null || input.allowShell();
        int timeout = positiveInt(input.connectTimeoutMs(), 10_000, "connect_timeout_ms");

        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("name", textOrDefault(input.name(), id));
        row.put("host", host);
        row.put("port", port);
        row.put("username", username);
        row.put("auth_type", authType);
        row.put("password", password);
        row.put("private_key_path", privateKeyPath);
        row.put("certificate_path", certificatePath);
        row.put("key_passphrase", passphrase);
        row.put("proxy_id", proxyId);
        row.put("jump_ssh_id", jumpSshId);
        row.put("host_key_checking", checking);
        row.put("known_hosts_path", textOrDefault(input.knownHostsPath(), "~/.ssh/known_hosts"));
        row.put("host_key_fingerprint", emptyToNull(input.hostKeyFingerprint()));
        row.put("allow_shell", allowShell);
        row.put("connect_timeout_ms", timeout);
        return row;
    }

    private static Map<String, Object> buildWorkspaceRow(WorkspaceItem input, Map<String, SshProfile> ssh) {
        require(input != null, "工作区定义不能为空");
        String id = requireId(input.id(), "工作区 id");
        String type = input.type() == null ? "" : input.type().trim().toLowerCase(Locale.ROOT);
        Map<String, Object> config = input.config() == null ? Map.of() : new LinkedHashMap<>(input.config());
        Map<String, Object> cleanConfig;
        if (type.equals("local")) {
            String root = LocalBackend.configOf(config).root();
            cleanConfig = Map.of("root", root);
        } else if (type.equals("ssh")) {
            SshBackend.Config c = SshBackend.configOf(config);
            require(ssh.containsKey(c.sshId()), "工作区引用的 SSH 配置不存在: " + c.sshId());
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("root", c.root());
            m.put("ssh_id", c.sshId());
            cleanConfig = m;
        } else {
            throw invalid("不支持的工作区后端类型: " + type);
        }
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("name", textOrDefault(input.name(), id));
        row.put("type", type);
        row.put("config", cleanConfig);
        return row;
    }

    private static WorkspaceItem parseItemRow(Map<String, Object> row) {
        Map<String, Object> config = row.get("config") instanceof Map<?, ?> m ? copyMap(m) : Map.of();
        return new WorkspaceItem(string(row.get("id")), string(row.get("name")), string(row.get("type")), config);
    }

    Snapshot snapshot() {
        Map<String, Object> values = settings.values(scope("global")).values();
        Map<String, ProxyProfile> proxies = new LinkedHashMap<>();
        for (Map<String, Object> row : listMaps(values.get(SSH_PROXIES))) {
            ProxyProfile p = parseProxy(row);
            proxies.put(p.id(), p);
        }
        Map<String, SshProfile> ssh = new LinkedHashMap<>();
        for (Map<String, Object> row : listMaps(values.get(SSH_CONFIGS))) {
            SshProfile s = parseSsh(row);
            ssh.put(s.id(), s);
        }
        List<WorkspaceItem> workspaces = new ArrayList<>();
        for (Map<String, Object> row : listMaps(values.get(WORKSPACE_ITEMS))) {
            String id = requiredText(string(row.get("id")), "工作区缺少 id");
            String type = requiredText(string(row.get("type")), "工作区缺少 type: " + id);
            Map<String, Object> config = row.get("config") instanceof Map<?, ?> m ? copyMap(m) : Map.of();
            workspaces.add(new WorkspaceItem(id, textOrDefault(string(row.get("name")), id), type, config));
        }
        if (workspaces.stream().noneMatch(w -> BUILTIN_DEFAULT_ID.equals(w.id()))) {
            Map<String, Object> config = Map.of("root", builtinLocalRoot);
            workspaces.add(new WorkspaceItem(BUILTIN_DEFAULT_ID, "默认本地工作区", "local", config));
        }
        String defaultId = emptyToNull(string(values.get(DEFAULT_WORKSPACE)));
        return new Snapshot(Collections.unmodifiableMap(proxies), Collections.unmodifiableMap(ssh),
            List.copyOf(workspaces), defaultId);
    }

    CatalogView view(Snapshot snapshot) {
        String effectiveDefault = effectiveDefaultId(snapshot);
        List<SshProfileView> sshViews = snapshot.sshProfiles().values().stream().map(p -> new SshProfileView(
            p.id(), p.name(), p.host(), p.port(), p.username(), p.authType(), p.privateKeyPath(),
            p.certificatePath(), p.proxyId(), p.jumpSshId(), p.hostKeyChecking(), p.knownHostsPath(),
            p.hostKeyFingerprint(), p.allowShell(), p.connectTimeoutMs(),
            p.password() != null && !p.password().isEmpty(),
            p.keyPassphrase() != null && !p.keyPassphrase().isEmpty())).toList();
        List<ProxyProfileView> proxyViews = snapshot.proxies().values().stream().map(p ->
            new ProxyProfileView(p.id(), p.name(), p.type(), p.host(), p.port(), p.username(),
                p.password() != null && !p.password().isEmpty())).toList();
        return new CatalogView(snapshot.workspaces(), effectiveDefault, sshViews, proxyViews);
    }

    String effectiveDefaultId(Snapshot snapshot) {
        if (snapshot.defaultId() != null
                && snapshot.workspaces().stream().anyMatch(w -> w.id().equals(snapshot.defaultId()))) {
            return snapshot.defaultId();
        }
        return snapshot.workspaces().isEmpty() ? BUILTIN_DEFAULT_ID : snapshot.workspaces().get(0).id();
    }

    private static void validateChain(List<SshProfile> profiles) {
        Map<String, SshProfile> byId = new HashMap<>();
        for (SshProfile p : profiles) byId.put(p.id(), p);
        for (SshProfile p : profiles) {
            if (p.jumpSshId() != null) {
                require(!p.id().equals(p.jumpSshId()), "SSH 跳板不能引用自身: " + p.id());
                require(byId.containsKey(p.jumpSshId()), "SSH 跳板不存在: " + p.jumpSshId());
            }
        }
        for (SshProfile p : profiles) {
            Set<String> seen = new HashSet<>();
            SshProfile cursor = p;
            int depth = 0;
            while (cursor.jumpSshId() != null) {
                require(seen.add(cursor.id()), "SSH 跳板配置存在循环引用: " + p.id());
                cursor = byId.get(cursor.jumpSshId());
                depth++;
                require(depth <= 4, "SSH 跳板链超过最大深度 4: " + p.id());
            }
        }
    }

    private List<WorkspaceItem> storedWorkspaces() {
        List<WorkspaceItem> result = new ArrayList<>();
        for (Map<String, Object> row : rawList(WORKSPACE_ITEMS)) {
            String id = string(row.get("id"));
            String type = string(row.get("type"));
            if (id != null && type != null) {
                Map<String, Object> config = row.get("config") instanceof Map<?, ?> m ? copyMap(m) : Map.of();
                result.add(new WorkspaceItem(id, string(row.get("name")), type, config));
            }
        }
        return result;
    }

    private static ProxyProfile parseProxy(Map<String, Object> row) {
        String id = requireId(string(row.get("id")), "代理 id");
        String type = string(row.get("type"));
        require(type != null && (type.equals("http") || type.equals("socks5")), "非法代理类型: " + type);
        String host = requiredText(string(row.get("host")), "代理 host 不能为空: " + id);
        int port = port(row.get("port") instanceof Number n ? n.intValue() : null, 8080, "代理 port");
        return new ProxyProfile(id, textOrDefault(string(row.get("name")), id), type, host, port,
            emptyToNull(string(row.get("username"))), string(row.get("password")));
    }

    private static SshProfile parseSsh(Map<String, Object> row) {
        String id = requireId(string(row.get("id")), "SSH id");
        String host = requiredText(string(row.get("host")), "SSH host 不能为空: " + id);
        String username = requiredText(string(row.get("username")), "SSH username 不能为空: " + id);
        String authType = string(row.get("auth_type"));
        require("password".equals(authType) || "private_key".equals(authType), "非法 SSH auth_type: " + authType);
        boolean allowShell = !(row.get("allow_shell") instanceof Boolean b) || b;
        int timeout = positiveInt(row.get("connect_timeout_ms") instanceof Number n ? n.intValue() : null,
            10_000, "connect_timeout_ms");
        return new SshProfile(id, textOrDefault(string(row.get("name")), id), host,
            port(row.get("port") instanceof Number n ? n.intValue() : null, 22, "SSH port"), username, authType,
            string(row.get("password")), string(row.get("private_key_path")), string(row.get("certificate_path")),
            string(row.get("key_passphrase")), emptyToNull(string(row.get("proxy_id"))),
            emptyToNull(string(row.get("jump_ssh_id"))),
            textOrDefault(string(row.get("host_key_checking")), "strict"),
            textOrDefault(string(row.get("known_hosts_path")), "~/.ssh/known_hosts"),
            emptyToNull(string(row.get("host_key_fingerprint"))), allowShell, timeout);
    }

    private List<Map<String, Object>> rawList(String key) {
        Object raw = settings.values(scope("global")).values().get(key);
        return listMaps(raw);
    }

    private void writeGlobal(Map<String, Object> values, List<String> clear) {
        settings.write(new Settings.Write(scope("global"), values, clear));
    }

    private static Settings.ScopeRef scope(String name) {
        return new Settings.ScopeRef(name, "");
    }

    private static List<Map<String, Object>> listMaps(Object raw) {
        if (raw == null) {
            return List.of();
        }
        if (!(raw instanceof List<?> list)) {
            throw invalid("设置项值必须是 JSON 数组");
        }
        List<Map<String, Object>> result = new ArrayList<>(list.size());
        for (Object item : list) {
            if (!(item instanceof Map<?, ?> map)) {
                throw invalid("设置项数组元素必须是 JSON 对象");
            }
            result.add(copyMap(map));
        }
        return result;
    }

    private static Map<String, Map<String, Object>> indexRaw(List<Map<String, Object>> rows) {
        Map<String, Map<String, Object>> result = new HashMap<>();
        for (Map<String, Object> row : rows) {
            String id = string(row.get("id"));
            if (id != null) result.put(id, row);
        }
        return result;
    }

    private static Map<String, Object> copyMap(Map<?, ?> map) {
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((k, v) -> copy.put(String.valueOf(k), v));
        return copy;
    }

    private static String secret(String next, String old) {
        return next == null || next.isEmpty() ? old : next;
    }

    private static String requiredText(Object value, String message) {
        String s = string(value);
        if (s == null || s.isBlank()) throw invalid(message);
        return s.trim();
    }

    private static String string(Object value) {
        return value == null ? null : value.toString();
    }

    private static String emptyToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String textOrDefault(String value, String fallback) {
        String s = emptyToNull(value);
        return s == null ? fallback : s;
    }

    private static String requireId(String value, String label) {
        String id = emptyToNull(value);
        if (id == null || !ID_PATTERN.matcher(id).matches()) {
            throw invalid(label + " 须匹配 ^[a-z][a-z0-9_-]*$: " + value);
        }
        return id;
    }

    private static int port(Integer value, int fallback, String label) {
        int port = value == null ? fallback : value;
        require(port >= 1 && port <= 65535, label + " 必须在 1-65535 之间");
        return port;
    }

    private static int positiveInt(Integer value, int fallback, String label) {
        int n = value == null ? fallback : value;
        require(n > 0 && n <= 600_000, label + " 必须是 1-600000 的正整数");
        return n;
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw invalid(message);
    }

    private static ServiceException invalid(String message) {
        return new ServiceException(400, "WORKSPACE_INVALID", message);
    }

    private static <T> List<T> safe(List<T> list) {
        return list == null ? List.of() : list;
    }

    record ProxyProfile(String id, String name, String type, String host, int port,
                        String username, String password) {
    }

    record SshProfile(String id, String name, String host, int port, String username, String authType,
                      String password, String privateKeyPath, String certificatePath, String keyPassphrase,
                      String proxyId, String jumpSshId, String hostKeyChecking, String knownHostsPath,
                      String hostKeyFingerprint, boolean allowShell, int connectTimeoutMs) {
    }

    record Snapshot(Map<String, ProxyProfile> proxies, Map<String, SshProfile> sshProfiles,
                    List<WorkspaceItem> workspaces, String defaultId) {
    }
}
