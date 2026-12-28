import assert from "node:assert/strict";
import {test} from "node:test";
import {createWorkspaceApi} from "../../main/js/src/sdk/workspace-api";
import {createSessionApi} from "../../main/js/src/sdk/session-api";
import {createThreadListAdapter} from "../../main/js/src/adapters/thread-list-adapter";
import type {SessionApi} from "../../main/js/src/sdk/session-api";

const wireCatalog = {
    items: [{id: "local-default", name: "默认本地工作区", type: "local", config: {root: "/tmp"}}],
    default_id: "local-default",
    ssh_profiles: [{
        id: "ssh-a", name: "SSH A", host: "10.0.0.1", port: 22, username: "u",
        auth_type: "password", private_key_path: null, certificate_path: null,
        proxy_id: "proxy-a", jump_ssh_id: null, host_key_checking: "strict",
        known_hosts_path: "~/.ssh/known_hosts", host_key_fingerprint: null,
        allow_shell: true, connect_timeout_ms: 10000, has_password: true, has_key_passphrase: false,
    }],
    proxies: [{id: "proxy-a", name: "代理", type: "http", host: "127.0.0.1", port: 8080, has_password: true}],
};

test("workspace-api 使用 snake_case wire 字段并映射 camelCase 视图", async () => {
    const calls: Array<{method: string; path: string; body: unknown}> = [];
    const api = createWorkspaceApi({
        transport: {
            async request(method, path, body) {
                calls.push({method, path, body});
                if (path.endsWith("/test")) return {success: true, message: "ok", latency_ms: 12};
                return wireCatalog;
            },
        },
    });
    const catalog = await api.findCatalog();
    assert.equal(catalog.defaultId, "local-default");
    assert.equal(catalog.sshProfiles[0].authType, "password");
    assert.equal(catalog.sshProfiles[0].hasPassword, true);
    assert.equal("password" in catalog.sshProfiles[0], false, "SDK 视图类型不含密码字段");

    await api.saveSshProfiles([{
        id: "ssh-a", name: "SSH A", host: "10.0.0.1", port: 22, username: "u",
        authType: "password", password: null, proxyId: "proxy-a", allowShell: false,
    }]);
    const sshBody = (calls[1].body as {items: Array<Record<string, unknown>>}).items[0];
    assert.equal(calls[1].path, "/v1/ai/workspaces/ssh-configs");
    assert.equal(calls[1].method, "PUT");
    assert.equal(sshBody.auth_type, "password");
    assert.equal(sshBody.proxy_id, "proxy-a");
    assert.equal(sshBody.allow_shell, false);
    assert.equal("authType" in sshBody, false);

    await api.saveDefinitions([{id: "w1", name: "远端", type: "ssh", config: {root: "/srv", ssh_id: "ssh-a"}}], "w1");
    const defBody = calls[2].body as {default_id: string; items: Array<{config: Record<string, unknown>}>};
    assert.equal(defBody.default_id, "w1");
    assert.deepEqual(defBody.items[0].config, {root: "/srv", ssh_id: "ssh-a"});

    const result = await api.testConnection({kind: "ssh", id: "ssh-a"});
    assert.deepEqual(result, {success: true, message: "ok", latencyMs: 12});
});

test("session-api 发送 workspace_id 并映射 workspaceId", async () => {
    let sentBody: Record<string, unknown> = {};
    const api = createSessionApi({
        fetch: (async (_url: string, init?: RequestInit) => {
            sentBody = JSON.parse(String(init?.body));
            return new Response(JSON.stringify({
                session_id: "s1",
                metadata: {title: "t", archived: false, created_at: "2026-01-01T00:00:00Z", expires_at: null},
                config: {agent_id: null, workspace_id: "ws-b"},
                state: {type: "IDLE"},
            }), {status: 200, headers: {"Content-Type": "application/json"}});
        }) as typeof globalThis.fetch,
    });
    const view = await api.createSession({title: "t", workspaceId: "ws-b"});
    assert.equal(sentBody.workspace_id, "ws-b");
    assert.equal(view.workspaceId, "ws-b");
});

test("thread-list-adapter 首次创建会话时透传草稿 workspaceId", async () => {
    const received: Array<Record<string, unknown>> = [];
    const sessionApi = {
        async createSession(input?: Record<string, unknown>) {
            received.push(input ?? {});
            return {
                id: "created-1", title: "新会话", createdAt: "2026-01-01T00:00:00Z",
                expiresAt: null, workspaceId: "ws-b", workspaceName: "乙目录",
            };
        },
    } as unknown as SessionApi;
    const adapter = createThreadListAdapter({
        sessionApi,
        getDraftConfig: () => ({workspaceId: "ws-b"}),
    });
    const initialized = await adapter.initialize("local-1", {});
    assert.equal(initialized?.remoteId, "created-1");
    assert.equal(received[0].workspaceId, "ws-b");
});
