package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.setting.service.Settings;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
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

    Snapshot snapshot() {
        Map<String, Object> values = this.settings.values(new Settings.ScopeRef(GLOBAL_SCOPE, "")).values();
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
        validateChain(new ArrayList<>(ssh.values()));
        List<Workspaces.WorkspaceItem> workspaces = new ArrayList<>();
        for (Map<String, Object> row : listMaps(values.get(WORKSPACE_ITEMS))) {
            String id = requiredText(string(row.get("id")), "工作区缺少 id");
            String type = requiredText(string(row.get("type")), "工作区缺少 type: " + id);
            Map<String, Object> config = row.get("config") instanceof Map<?, ?> m ? copyMap(m) : Map.of();
            workspaces.add(new Workspaces.WorkspaceItem(id, textOrDefault(string(row.get("name")), id), type, config));
        }
        if (workspaces.stream().noneMatch(w -> BUILTIN_DEFAULT_ID.equals(w.id()))) {
            Map<String, Object> config = Map.of("root", this.builtinLocalRoot);
            workspaces.add(new Workspaces.WorkspaceItem(BUILTIN_DEFAULT_ID, "默认本地工作区", "local", config));
        }
        String defaultId = emptyToNull(string(values.get(DEFAULT_WORKSPACE)));
        return new Snapshot(Collections.unmodifiableMap(proxies), Collections.unmodifiableMap(ssh),
            List.copyOf(workspaces), defaultId);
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

    private static Map<String, Object> copyMap(Map<?, ?> map) {
        Map<String, Object> copy = new LinkedHashMap<>();
        map.forEach((k, v) -> copy.put(String.valueOf(k), v));
        return copy;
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

    record ProxyProfile(String id, String name, String type, String host, int port,
                        String username, String password) {
    }

    record SshProfile(String id, String name, String host, int port, String username, String authType,
                      String password, String privateKeyPath, String certificatePath, String keyPassphrase,
                      String proxyId, String jumpSshId, String hostKeyChecking, String knownHostsPath,
                      String hostKeyFingerprint, boolean allowShell, int connectTimeoutMs) {
    }

    record Snapshot(Map<String, ProxyProfile> proxies, Map<String, SshProfile> sshProfiles,
                    List<Workspaces.WorkspaceItem> workspaces, String defaultId) {
    }
}
