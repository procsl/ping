package cn.procsl.ping.boot.agent.workspace;

import java.time.Duration;
import java.util.List;

interface WorkspaceBackend {

    Workspace.Stat stat(String relativePath);

    List<Workspace.Entry> list(String relativePath);

    byte[] read(String relativePath, long maxBytes);

    void write(String relativePath, byte[] content);

    default Workspace.ExecResult exec(String command, Duration timeout) {
        throw new WorkspaceException(400, "WORKSPACE_EXEC_UNSUPPORTED", "当前工作区不支持命令执行");
    }

    default List<Workspace.SearchHit> search(String baseRelativePath, Workspace.SearchQuery query) {
        return Workspace.genericSearch(this, baseRelativePath, query);
    }
}
