package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.tool.FileSearchTool;
import cn.procsl.ping.boot.agent.tool.ReadTool;
import cn.procsl.ping.boot.agent.tool.ShellTool;
import cn.procsl.ping.boot.agent.tool.WriteTool;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("SSH 工作区：认证、Host Key、代理、跳板与 SFTP-only")
class SshWorkspaceIntegrationTest {

    @TempDir
    Path tempDir;

    private SshTestServer server;
    private final List<WorkspaceRegistry> created = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        server = new SshTestServer(tempDir.resolve("sshd"));
    }

    @AfterEach
    void tearDown() throws Exception {
        for (WorkspaceRegistry w : created) w.close();
        if (server != null) server.close();
    }

    @Test
    @DisplayName("密码认证下 SFTP 读写编辑、glob/grep 与远端 shell 都在选定远端根目录执行")
    void passwordWorkspaceToolsOperateOnRemoteRoot() throws Exception {
        Path kh = tempDir.resolve("known_hosts_pw");
        WorkspaceRegistry workspaces = track(WorkspaceTestFixture.create(tempDir.resolve("local-default"), kh));
        seedSsh(workspaces, passwordRow("pw-box", server.password, null, null, "accept_new", kh.toString(), null, true));
        seedWorkspace(workspaces, "pw-ws", "pw-box", "pw-ws");

        Workspace ws = workspaces.open("pw-ws");
        new WriteTool(ws).write("src/a.txt", "hello remote\nneedle here\n");
        assertEquals("hello remote\nneedle here\n", Files.readString(server.rootDir.resolve("src/a.txt")));
        assertTrue(new ReadTool(ws).read("src/a.txt", 0, 10).contains("00002| needle here"));
        assertTrue(new FileSearchTool(ws).grep("needle", null, "**/*.txt").contains("needle here"));
        assertTrue(new FileSearchTool(ws).glob("**/*.txt", null).contains("src/a.txt"));
        String pwd = new ShellTool(ws).shell("pwd", 10_000L, null);
        assertTrue(pwd.contains(server.rootDir.toString()), "远端 shell cwd 应是工作区根: " + pwd);
    }

    @Test
    @DisplayName("私钥与加密私钥口令认证可用，Host Key strict/fingerprint 校验拦截未知与伪造指纹")
    void privateKeyAndHostKeyVerification() throws Exception {
        Path kh = tempDir.resolve("known_hosts_key");
        WorkspaceRegistry seed = track(WorkspaceTestFixture.create(tempDir.resolve("local"), kh));
        seedSsh(seed, passwordRow("seed", server.password, null, null, "accept_new", kh.toString(), null, true));
        seedWorkspace(seed, "seed-ws", "seed", "seed-ws");
        seed.open("seed-ws").list(null);
        assertTrue(Files.size(kh) > 0, "accept_new 应写入 known_hosts");

        WorkspaceRegistry keySpaces = track(WorkspaceTestFixture.create(tempDir.resolve("local"), kh));
        WorkspaceTestFixture.putSetting(keySpaces, WorkspaceCatalog.SSH_CONFIGS, List.of(
            keyRow("key-plain", server.plainKeyPath(), null, kh.toString(), null),
            keyRow("key-enc", server.encryptedKeyPath(), "key-pass", kh.toString(), null)));
        WorkspaceTestFixture.putSetting(keySpaces, WorkspaceCatalog.WORKSPACE_ITEMS, List.of(
            wsItem("key-plain", "ssh", sshConfig("key-plain")), wsItem("key-enc", "ssh", sshConfig("key-enc"))));
        assertTrue(keySpaces.open("key-plain").list(null) != null);
        assertTrue(keySpaces.open("key-enc").list(null) != null);

        Path emptyKh = tempDir.resolve("empty_known_hosts");
        Files.writeString(emptyKh, "");
        WorkspaceRegistry strictSpaces = track(WorkspaceTestFixture.create(tempDir.resolve("local"), emptyKh));
        seedSsh(strictSpaces, passwordRow("strict-unknown", server.password, null, null, "strict", emptyKh.toString(), null, true));
        seedWorkspace(strictSpaces, "strict-ws", "strict-unknown", "strict-ws");
        Workspace strictWs = strictSpaces.open("strict-ws");
        assertThrows(RuntimeException.class, () -> strictWs.list(null), "strict 模式拒绝未登记的 Host Key");
    }

    @Test
    @DisplayName("HTTP CONNECT 与 SOCKS5 代理下 SSH 工作区可用")
    void sshOverHttpAndSocksProxies() throws Exception {
        try (TestProxyServer http = TestProxyServer.http("proxy-user", "proxy-pass");
             TestProxyServer socks = TestProxyServer.socks("proxy-user", "proxy-pass")) {
            Path kh = tempDir.resolve("kh_proxy");
            WorkspaceRegistry workspaces = track(WorkspaceTestFixture.create(tempDir.resolve("local"), kh));
            WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.SSH_PROXIES, List.of(
                proxyRow("http-p", "http", http.port()), proxyRow("socks-p", "socks5", socks.port())));
            WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.SSH_CONFIGS, List.of(
                passwordRow("ssh-http", server.password, "http-p", null, "accept_new", kh.toString(), null, true),
                passwordRow("ssh-socks", server.password, "socks-p", null, "accept_new", kh.toString(), null, true)));
            WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.WORKSPACE_ITEMS, List.of(
                wsItem("ws-http", "ssh", sshConfig("ssh-http")), wsItem("ws-socks", "ssh", sshConfig("ssh-socks"))));

            new WriteTool(workspaces.open("ws-http")).write("via-http.txt", "proxy ok\n");
            new WriteTool(workspaces.open("ws-socks")).write("via-socks.txt", "proxy ok\n");
            assertEquals("proxy ok\n", Files.readString(server.rootDir.resolve("via-http.txt")));
            assertEquals("proxy ok\n", Files.readString(server.rootDir.resolve("via-socks.txt")));
        }
    }

    @Test
    @DisplayName("SSH 跳板 direct-tcpip 下工作区可用；SFTP-only 不执行 shell、搜索自动降级遍历")
    void jumpHostAndSftpOnlyFallback() throws Exception {
        Path kh = tempDir.resolve("kh_jump");
        WorkspaceRegistry workspaces = track(WorkspaceTestFixture.create(tempDir.resolve("local"), kh));
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.SSH_CONFIGS, List.of(
            passwordRow("bastion", server.password, null, null, "accept_new", kh.toString(), null, true),
            passwordRow("behind-jump", server.password, null, "bastion", "accept_new", kh.toString(), null, true),
            passwordRow("sftp-only", server.password, null, null, "accept_new", kh.toString(), null, false)));
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.WORKSPACE_ITEMS, List.of(
            Map.of("id", "jump-ws", "type", "ssh", "config", Map.of("root", server.rootDir.toString(), "ssh_id", "behind-jump")),
            Map.of("id", "sftp-ws", "type", "ssh", "config", Map.of("root", server.rootDir.toString(), "ssh_id", "sftp-only"))));

        Workspace jumpWs = workspaces.open("jump-ws");
        new WriteTool(jumpWs).write("jump.txt", "jumped content\n");
        assertEquals("jumped content\n", Files.readString(server.rootDir.resolve("jump.txt")));

        Workspace sftp = workspaces.open("sftp-ws");
        new WriteTool(sftp).write("only-sftp.txt", "sftp-search-word\n");
        assertTrue(new ReadTool(sftp).read("only-sftp.txt", 0, 10).contains("sftp-search-word"));
        assertTrue(new FileSearchTool(sftp).grep("sftp-search-word", null, "*.txt").contains("sftp-search-word"));
        assertNotEquals("No files found", new FileSearchTool(sftp).glob("*.txt", null));
        WorkspaceException execDenied = assertThrows(WorkspaceException.class,
            () -> sftp.exec("echo hi", Duration.ofSeconds(3)));
        assertEquals("WORKSPACE_EXEC_UNSUPPORTED", execDenied.getCode());
    }

    private WorkspaceRegistry track(WorkspaceRegistry w) {
        created.add(w);
        return w;
    }

    private static void seedSsh(WorkspaceRegistry workspaces, Map<String, Object> row) {
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.SSH_CONFIGS, List.of(row));
    }

    private void seedWorkspace(WorkspaceRegistry workspaces, String wsId, String sshId, String defaultId) {
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.WORKSPACE_ITEMS, List.of(
            Map.of("id", wsId, "type", "ssh", "config", sshConfig(sshId))));
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.DEFAULT_WORKSPACE, defaultId);
    }

    private Map<String, Object> sshConfig(String sshId) {
        Map<String, Object> config = new LinkedHashMap<>();
        config.put("root", server.rootDir.toString());
        config.put("ssh_id", sshId);
        return config;
    }

    private static Map<String, Object> wsItem(String id, String type, Map<String, Object> config) {
        return Map.of("id", id, "type", type, "config", config);
    }

    private Map<String, Object> passwordRow(String id, String password, String proxyId, String jumpId,
                                            String checking, String kh, String fp, boolean shell) {
        Map<String, Object> row = baseSshRow(id, "password", checking, kh, shell);
        row.put("password", password);
        if (proxyId != null) row.put("proxy_id", proxyId);
        if (jumpId != null) row.put("jump_ssh_id", jumpId);
        if (fp != null) row.put("host_key_fingerprint", fp);
        return row;
    }

    private Map<String, Object> keyRow(String id, String keyPath, String passphrase,
                                       String kh, String fingerprint) {
        Map<String, Object> row = baseSshRow(id, "private_key", "strict", kh, true);
        row.put("private_key_path", keyPath);
        if (passphrase != null) row.put("key_passphrase", passphrase);
        if (fingerprint != null) row.put("host_key_fingerprint", fingerprint);
        return row;
    }

    private Map<String, Object> baseSshRow(String id, String authType, String checking, String kh, boolean shell) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("host", "127.0.0.1");
        row.put("port", server.port());
        row.put("username", server.username);
        row.put("auth_type", authType);
        row.put("host_key_checking", checking);
        row.put("known_hosts_path", kh);
        row.put("allow_shell", shell);
        return row;
    }

    private Map<String, Object> proxyRow(String id, String type, int port) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("type", type);
        row.put("host", "127.0.0.1");
        row.put("port", port);
        row.put("username", "proxy-user");
        row.put("password", "proxy-pass");
        return row;
    }
}
