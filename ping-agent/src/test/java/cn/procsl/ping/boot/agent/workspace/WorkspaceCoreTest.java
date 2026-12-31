package cn.procsl.ping.boot.agent.workspace;

import cn.procsl.ping.boot.agent.tool.EditTool;
import cn.procsl.ping.boot.agent.tool.FileSearchTool;
import cn.procsl.ping.boot.agent.tool.ReadTool;
import cn.procsl.ping.boot.agent.tool.ShellTool;
import cn.procsl.ping.boot.agent.tool.WriteTool;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DisplayName("工作区配置与本地后端隔离")
class WorkspaceCoreTest {

    @TempDir
    Path tempDir;

    @Test
    @DisplayName("open 从 Settings 读取目录并拒绝坏引用与非法跳板链")
    void openReadsCatalogFromSettingsAndRejectsBrokenRefs() {
        WorkspaceRegistry workspaces = WorkspaceTestFixture.create(tempDir);
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.SSH_CONFIGS, List.of(
            Map.of("id", "ssh-a", "host", "127.0.0.1", "username", "u",
                "auth_type", "password", "password", "p", "proxy_id", "missing-proxy")));
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.WORKSPACE_ITEMS, List.of(
            Map.of("id", "ssh-a-ws", "name", "远端目录", "type", "ssh",
                "config", Map.of("root", "/srv/app", "ssh_id", "ssh-a"))));
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.DEFAULT_WORKSPACE, "ssh-a-ws");

        assertEquals("ssh-a-ws", workspaces.openDefault().id());
        assertEquals("ssh-a-ws", workspaces.open("ssh-a-ws").id());
        assertThrows(WorkspaceException.class, () -> workspaces.open("missing-ws"));

        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.SSH_CONFIGS, List.of(
            Map.of("id", "self-jump", "host", "127.0.0.1", "username", "u",
                "auth_type", "password", "password", "p", "jump_ssh_id", "self-jump")));
        assertThrows(WorkspaceException.class, () -> workspaces.open("ssh-a-ws"));
        workspaces.close();
    }

    @Test
    @DisplayName("内置默认本地工作区与显式选择的本地工作区隔离，越界与软链逃逸被拒绝")
    void localBackendsAreIsolatedAndContained() throws Exception {
        Path rootA = Files.createDirectories(tempDir.resolve("a"));
        Path rootB = Files.createDirectories(tempDir.resolve("b"));
        Path outside = Files.writeString(tempDir.resolve("secret.txt"), "outside");
        Files.createSymbolicLink(rootA.resolve("link-out"), outside);

        WorkspaceRegistry workspaces = WorkspaceTestFixture.create(rootA);
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.WORKSPACE_ITEMS, List.of(
            Map.of("id", "ws-a", "type", "local", "config", Map.of("root", rootA.toString())),
            Map.of("id", "ws-b", "type", "local", "config", Map.of("root", rootB.toString()))));
        WorkspaceTestFixture.putSetting(workspaces, WorkspaceCatalog.DEFAULT_WORKSPACE, "ws-a");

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

        WorkspaceException outsidePath = assertThrows(WorkspaceException.class,
            () -> a.readText("../secret.txt"));
        assertEquals("WORKSPACE_PATH_OUTSIDE", outsidePath.getCode());
        assertThrows(WorkspaceException.class, () -> a.readText(rootB + "/any.txt"));
        WorkspaceException symlinkEscape = assertThrows(WorkspaceException.class,
            () -> a.readText("link-out"));
        assertEquals("WORKSPACE_PATH_OUTSIDE", symlinkEscape.getCode());
        workspaces.close();
    }
}
