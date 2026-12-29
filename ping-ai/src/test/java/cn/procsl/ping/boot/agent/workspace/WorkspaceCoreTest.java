package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.common.ServiceException;
import cn.procsl.ping.boot.agent.tool.EditTool;
import cn.procsl.ping.boot.agent.tool.FileSearchTool;
import cn.procsl.ping.boot.agent.tool.ReadTool;
import cn.procsl.ping.boot.agent.tool.ShellTool;
import cn.procsl.ping.boot.agent.tool.WriteTool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("工作区配置与本地后端隔离")
class WorkspaceCoreTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("工作区与 SSH/代理配置存于 Settings，密码脱敏、留空保留并拒绝坏引用")
    @SuppressWarnings("unchecked")
    void catalogPersistsSecretsMaskedAndRetained() {
        Workspaces workspaces = TestWorkspaces.create(tempDir);
        workspaces.saveProxies(List.of(new Workspaces.ProxyProfileInput(
            "proxy-a", "代理A", "http", "127.0.0.1", 18080, "pu", "proxy-secret")));

        String sshSecret = "{{SECRET_tkthg3qi}}";
        workspaces.saveSshProfiles(List.of(new Workspaces.SshProfileInput(
            "ssh-a", "服务器A", "127.0.0.1", 22, "user", "password", sshSecret, null, null, null,
            "proxy-a", null, "strict", null, null, true, 8000)));
        Workspaces.CatalogView view = workspaces.saveDefinitions(List.of(
            new Workspaces.WorkspaceItem("local-a", "本地目录", "local", Map.of("root", tempDir.toString())),
            new Workspaces.WorkspaceItem("ssh-a-ws", "远端目录", "ssh",
                Map.of("root", "/srv/app", "ssh_id", "ssh-a"))), "local-a");

        String json = JsonMapper.builder().build().writeValueAsString(view);
        assertFalse(json.contains(sshSecret), "目录视图不能泄露 SSH 密码");
        assertFalse(json.contains("proxy-secret"), "目录视图不能泄露代理密码");
        assertEquals("local-a", view.defaultId());
        assertTrue(view.items().stream().anyMatch(i -> WorkspaceCatalog.BUILTIN_DEFAULT_ID.equals(i.id())));

        workspaces.saveSshProfiles(List.of(new Workspaces.SshProfileInput(
            "ssh-a", "服务器A新名", "127.0.0.1", 22, "user", "password", null, null, null, null,
            "proxy-a", null, "strict", null, null, true, 8000)));
        List<Map<String, Object>> sshRows = (List<Map<String, Object>>) TestWorkspaces
            .globalValues(workspaces).get(WorkspaceCatalog.SSH_CONFIGS);
        assertEquals(sshSecret, sshRows.get(0).get("password"), "密码留空应保留原密钥");
        assertEquals("服务器A新名", sshRows.get(0).get("name"));

        assertThrows(ServiceException.class, () -> workspaces.saveProxies(List.of()));
        assertThrows(ServiceException.class, () -> workspaces.saveDefinitions(List.of(
            new Workspaces.WorkspaceItem("bad", "坏引用", "ssh",
                Map.of("root", "/x", "ssh_id", "missing"))), null));
        assertThrows(ServiceException.class, () -> workspaces.saveSshProfiles(List.of(
            new Workspaces.SshProfileInput("self-jump", null, "h", 22, "u", "password", "p", null,
                null, null, null, "self-jump", null, null, null, null, null))));
        workspaces.close();
    }

    @Test
    @DisplayName("内置默认本地工作区与显式选择的本地工作区隔离，越界与软链逃逸被拒绝")
    void localBackendsAreIsolatedAndContained() throws Exception {
        Path rootA = Files.createDirectories(tempDir.resolve("a"));
        Path rootB = Files.createDirectories(tempDir.resolve("b"));
        Path outside = Files.writeString(tempDir.resolve("secret.txt"), "outside");
        Files.createSymbolicLink(rootA.resolve("link-out"), outside);

        Workspaces workspaces = TestWorkspaces.create(rootA);
        workspaces.saveDefinitions(List.of(
            new Workspaces.WorkspaceItem("ws-a", "A", "local", Map.of("root", rootA.toString())),
            new Workspaces.WorkspaceItem("ws-b", "B", "local", Map.of("root", rootB.toString()))), "ws-a");
        Workspace a = workspaces.open("ws-a");
        Workspace b = workspaces.open("ws-b");
        assertEquals("ws-a", workspaces.openDefault().id());

        new WriteTool(a).write("docs/a.txt", "alpha\nneedle-a\n");
        new EditTool(a).edit("docs/a.txt", "alpha", "beta", false);
        assertTrue(Files.readString(rootA.resolve("docs/a.txt")).contains("beta"));
        assertFalse(Files.exists(rootB.resolve("docs/a.txt")));
        assertTrue(new ReadTool(a).read("docs/a.txt", 0, 5).contains("beta"));
        assertTrue(new FileSearchTool(a).grep("needle", null, "**/*.txt").contains("needle-a"));
        assertTrue(new ShellTool(a).shell("pwd", 5000L, null).contains(rootA.toString()));

        ServiceException outsidePath = assertThrows(ServiceException.class,
            () -> a.readText("../secret.txt"));
        assertEquals("WORKSPACE_PATH_OUTSIDE", outsidePath.getCode());
        assertThrows(ServiceException.class, () -> a.readText(rootB + "/any.txt"));
        ServiceException symlinkEscape = assertThrows(ServiceException.class,
            () -> a.readText("link-out"));
        assertEquals("WORKSPACE_PATH_OUTSIDE", symlinkEscape.getCode());
        workspaces.close();
    }
}
