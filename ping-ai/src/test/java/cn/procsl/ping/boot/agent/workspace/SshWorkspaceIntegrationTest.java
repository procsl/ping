package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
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
import java.util.Base64;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("SSH 工作区：认证、Host Key、代理、跳板与 SFTP-only")
class SshWorkspaceIntegrationTest {

    @TempDir
    Path tempDir;

    private SshTestServer server;
    private final List<Workspaces> created = new ArrayList<>();

    @BeforeEach
    void setUp() throws Exception {
        server = new SshTestServer(tempDir.resolve("sshd"));
    }

    @AfterEach
    void tearDown() throws Exception {
        for (Workspaces w : created) w.close();
        if (server != null) server.close();
    }

    @Test
    @DisplayName("密码认证下 SFTP 读写编辑、glob/grep 与远端 shell 都在选定远端根目录执行")
    void passwordWorkspaceToolsOperateOnRemoteRoot() throws Exception {
        Path kh = tempDir.resolve("known_hosts_pw");
        Workspaces workspaces = track(TestWorkspaces.create(tempDir.resolve("local-default"), kh));
        workspaces.saveSshProfiles(List.of(passwordInput("pw-box", server.password,
            null, null, "accept_new", kh.toString(), null, true)));
        workspaces.saveDefinitions(List.of(new Workspaces.WorkspaceItem("pw-ws", "远端", "ssh",
            Map.of("root", server.rootDir.toString(), "ssh_id", "pw-box"))), "pw-ws");

        Workspace ws = workspaces.open("pw-ws");
        new WriteTool(ws).write("src/a.txt", "hello remote\nneedle here\n");
        assertEquals("hello remote\nneedle here\n", Files.readString(server.rootDir.resolve("src/a.txt")));
        assertTrue(new ReadTool(ws).read("src/a.txt", 0, 10).contains("00002| needle here"));
        assertTrue(new FileSearchTool(ws).grep("needle", null, "**/*.txt").contains("needle here"));
        assertTrue(new FileSearchTool(ws).glob("**/*.txt", null).contains("src/a.txt"));
        String pwd = new ShellTool(ws).shell("pwd", 10_000L, null);
        assertTrue(pwd.contains(server.rootDir.toString()), "远端 shell cwd 应是工作区根: " + pwd);

        Workspaces.TestResult ok = workspaces.test(new Workspaces.TestRequest("workspace", "pw-ws",
            null, null, null));
        assertTrue(ok.success(), ok.message());

        Workspaces.TestResult badPassword = workspaces.test(new Workspaces.TestRequest("ssh", null,
            passwordInput("bad-pw", "wrong-password", null, null, "strict", kh.toString(), null, true),
            null, null));
        assertFalse(badPassword.success());
        assertFalse(String.valueOf(badPassword.message()).contains(server.password));
    }

    @Test
    @DisplayName("私钥与加密私钥口令认证可用，Host Key strict/fingerprint 校验拦截未知与伪造指纹")
    void privateKeyAndHostKeyVerification() throws Exception {
        Path kh = tempDir.resolve("known_hosts_key");
        Workspaces seed = track(TestWorkspaces.create(tempDir.resolve("local"), kh));
        seed.saveSshProfiles(List.of(passwordInput("seed", server.password,
            null, null, "accept_new", kh.toString(), null, true)));
        Workspaces.TestResult seedResult = seed.test(new Workspaces.TestRequest("ssh", "seed", null, null, null));
        assertTrue(seedResult.success(), seedResult.message());
        assertTrue(Files.size(kh) > 0, "accept_new 应写入 known_hosts");

        Workspaces workspaces = track(TestWorkspaces.create(tempDir.resolve("local"), kh));
        workspaces.saveSshProfiles(List.of(
            keyInput("key-plain", server.plainKeyPath(), null, kh.toString(), null),
            keyInput("key-enc", server.encryptedKeyPath(), "key-pass", kh.toString(), null)));
        for (String id : List.of("key-plain", "key-enc")) {
            Workspaces.TestResult r = workspaces.test(new Workspaces.TestRequest("ssh", id, null, null, null));
            assertTrue(r.success(), id + " -> " + r.message());
        }

        Path emptyKh = tempDir.resolve("empty_known_hosts");
        Files.writeString(emptyKh, "");
        Workspaces.TestResult strictReject = workspaces.test(new Workspaces.TestRequest("ssh", null,
            passwordInput("strict-unknown", server.password, null, null, "strict", emptyKh.toString(), null, true),
            null, null));
        assertFalse(strictReject.success(), "strict 模式拒绝未登记的 Host Key");

        Workspaces.TestResult wrongPin = workspaces.test(new Workspaces.TestRequest("ssh", null,
            keyInput("wrong-pin", server.plainKeyPath(), null, kh.toString(), "SHA256:invalidpin"),
            null, null));
        assertFalse(wrongPin.success());

        String blob = Files.readAllLines(kh).stream().filter(l -> !l.isBlank()).findFirst().orElseThrow()
            .trim().split("\\s+")[2];
        String realFingerprint = SshConnections.hostKeyFingerprint(Base64.getDecoder().decode(blob));
        Workspaces.TestResult pinOk = workspaces.test(new Workspaces.TestRequest("ssh", null,
            keyInput("pin-ok", server.plainKeyPath(), null, kh.toString(), realFingerprint), null, null));
        assertTrue(pinOk.success(), pinOk.message());
    }

    @Test
    @DisplayName("HTTP CONNECT 与 SOCKS5 代理下 SSH 工作区可用，配置冲突与代理密码保留生效")
    void sshOverHttpAndSocksProxies() throws Exception {
        try (TestProxyServer http = TestProxyServer.http("proxy-user", "proxy-pass");
             TestProxyServer socks = TestProxyServer.socks("proxy-user", "proxy-pass")) {
            Path kh = tempDir.resolve("kh_proxy");
            Workspaces workspaces = track(TestWorkspaces.create(tempDir.resolve("local"), kh));
            workspaces.saveProxies(List.of(
                new Workspaces.ProxyProfileInput("http-p", "HTTP代理", "http", "127.0.0.1", http.port(),
                    "proxy-user", "proxy-pass"),
                new Workspaces.ProxyProfileInput("socks-p", "SOCKS代理", "socks5", "127.0.0.1", socks.port(),
                    "proxy-user", "proxy-pass")));
            workspaces.saveSshProfiles(List.of(
                sshWithProxy("ssh-http", "http-p", kh.toString()),
                sshWithProxy("ssh-socks", "socks-p", kh.toString())));
            for (String sshId : List.of("ssh-http", "ssh-socks")) {
                Workspaces.TestResult r = workspaces.test(new Workspaces.TestRequest("ssh", sshId, null, null, null));
                assertTrue(r.success(), sshId + " -> " + r.message());
            }

            assertThrows(ServiceException.class, () -> workspaces.saveSshProfiles(List.of(
                passwordInput("both", server.password, "http-p", "ssh-http", "strict", kh.toString(), null, true))));
            assertTrue(workspaces.test(new Workspaces.TestRequest("proxy", null, null,
                new Workspaces.ProxyProfileInput("http-p", "HTTP代理", "http", "127.0.0.1", http.port(),
                    "proxy-user", null), null)).success());
        }
    }

    @Test
    @DisplayName("SSH 跳板 direct-tcpip 下工作区可用；SFTP-only 不执行 shell、搜索自动降级遍历")
    void jumpHostAndSftpOnlyFallback() throws Exception {
        Path kh = tempDir.resolve("kh_jump");
        Workspaces workspaces = track(TestWorkspaces.create(tempDir.resolve("local"), kh));
        workspaces.saveSshProfiles(List.of(
            passwordInput("bastion", server.password, null, null, "accept_new", kh.toString(), null, true),
            passwordInput("behind-jump", server.password, null, "bastion", "accept_new", kh.toString(), null, true),
            passwordInput("sftp-only", server.password, null, null, "accept_new", kh.toString(), null, false)));
        workspaces.saveDefinitions(List.of(
            new Workspaces.WorkspaceItem("jump-ws", "跳板后目录", "ssh",
                Map.of("root", server.rootDir.toString(), "ssh_id", "behind-jump")),
            new Workspaces.WorkspaceItem("sftp-ws", "纯SFTP目录", "ssh",
                Map.of("root", server.rootDir.toString(), "ssh_id", "sftp-only"))), "jump-ws");

        Workspaces.TestResult jumpTest = workspaces.test(new Workspaces.TestRequest("workspace", "jump-ws", null, null, null));
        assertTrue(jumpTest.success(), jumpTest.message());
        Workspace jumpWs = workspaces.open("jump-ws");
        new WriteTool(jumpWs).write("jump.txt", "jumped content\n");
        assertEquals("jumped content\n", Files.readString(server.rootDir.resolve("jump.txt")));

        Workspace sftp = workspaces.open("sftp-ws");
        new WriteTool(sftp).write("only-sftp.txt", "sftp-search-word\n");
        assertTrue(new ReadTool(sftp).read("only-sftp.txt", 0, 10).contains("sftp-search-word"));
        assertTrue(new FileSearchTool(sftp).grep("sftp-search-word", null, "*.txt").contains("sftp-search-word"));
        assertNotEquals("No files found", new FileSearchTool(sftp).glob("*.txt", null));
        ServiceException execDenied = assertThrows(ServiceException.class,
            () -> sftp.exec("echo hi", Duration.ofSeconds(3)));
        assertEquals("WORKSPACE_EXEC_UNSUPPORTED", execDenied.getCode());
    }

    private Workspaces track(Workspaces w) {
        created.add(w);
        return w;
    }

    private Workspaces.SshProfileInput passwordInput(String id, String password, String proxyId, String jumpId,
                                                     String checking, String kh, String fp, boolean shell) {
        return new Workspaces.SshProfileInput(id, id, "127.0.0.1", server.port(), server.username, "password",
            password, null, null, null, proxyId, jumpId, checking, kh, fp, shell, 10_000);
    }

    private Workspaces.SshProfileInput sshWithProxy(String id, String proxyId, String kh) {
        return passwordInput(id, server.password, proxyId, null, "accept_new", kh, null, true);
    }

    private Workspaces.SshProfileInput keyInput(String id, String keyPath, String passphrase,
                                               String kh, String fingerprint) {
        return new Workspaces.SshProfileInput(id, id, "127.0.0.1", server.port(), server.username, "private_key",
            null, keyPath, null, passphrase, null, null, "strict", kh, fingerprint, true, 10_000);
    }
}
