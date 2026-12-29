package cn.procsl.ping.boot.agent.tool;

import cn.procsl.ping.boot.agent.workspace.Workspace;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

final class ToolFileLocks {

    private static final Map<String, Object> LOCKS = new ConcurrentHashMap<>();

    private ToolFileLocks() {
    }

    static Object lock(Workspace workspace, String relativePath) {
        String key = workspace.projectKey() + "|" + workspace.fullPath(relativePath);
        return LOCKS.computeIfAbsent(key, k -> new Object());
    }
}
