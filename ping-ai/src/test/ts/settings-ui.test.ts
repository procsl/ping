import assert from "node:assert/strict";
import {test} from "node:test";
import {
    mergeSessionUpdate,
    sessionToolOverrides,
    toolToggleUpdate,
} from "../../main/js/src/app/settingsUi";
import {createConfigApi} from "../../main/js/src/sdk/config-api";
import {createSettingsApi} from "../../main/js/src/sdk/settings-api";
import {createSessionApi} from "../../main/js/src/sdk/session-api";
import {createThreadListAdapter} from "../../main/js/src/adapters/thread-list-adapter";
import type {SessionApi} from "../../main/js/src/sdk/session-api";
import type {ToolConfigView} from "../../main/js/src/sdk/types";
import {
    GLOBAL_SCOPE,
    SETTING_KEYS,
    addPermissionRule,
    normalizePermissionRule,
    parseDefaultModelRef,
    parsePermissionRules,
    removePermissionRule,
    samePermissionRules,
    serializePermissionRules,
} from "../../main/js/src/app/settings/settingsModel";

const tools: ToolConfigView[] = [
    {name: "read", description: "读取", defaultRequiresConfirmation: false, requiresConfirmation: false},
    {name: "write", description: "写入", defaultRequiresConfirmation: true, requiresConfirmation: true},
    {name: "shell", description: "命令", defaultRequiresConfirmation: true, requiresConfirmation: true},
];

test("会话工具确认只保存相对全局默认的显式覆盖", () => {
    assert.deepEqual(sessionToolOverrides(tools, {
        read: false,
        write: true,
        shell: true,
    }), {});
    assert.deepEqual(sessionToolOverrides(tools, {
        read: true,
        write: false,
        shell: true,
    }), {read: true, write: false});
    assert.deepEqual(sessionToolOverrides(tools, {}), {});
    assert.deepEqual(sessionToolOverrides(tools, {read: true}), {read: true});
});

test("全局工具开关切换只提交被修改的单个工具", () => {
    assert.deepEqual(toolToggleUpdate(tools[0]), {read: true});
    assert.deepEqual(toolToggleUpdate(tools[1]), {write: false});
    assert.deepEqual(toolToggleUpdate(tools[2]), {shell: false});
});

test("会话配置合并仅保留显式修改字段，不固化继承值", () => {
    const current = {
        agentId: 1,
        modelId: 2,
        modelName: "mock-model",
        reasoningEffort: "low",
        toolConfirmations: {read: false, write: true, shell: true},
    };
    const reasoningOnly = mergeSessionUpdate(current, {reasoningEffort: "high"});
    assert.deepEqual(reasoningOnly, {reasoningEffort: "high"});
    assert.equal("agentId" in reasoningOnly, false);
    assert.equal("modelId" in reasoningOnly, false);
    assert.equal("toolConfirmations" in reasoningOnly, false);

    const explicit = mergeSessionUpdate(current, {
        agentId: 3,
        toolConfirmations: {write: false},
    });
    assert.deepEqual(explicit, {
        agentId: 3,
        toolConfirmations: {write: false},
    });

    const cleared = mergeSessionUpdate(current, {
        modelId: null,
        modelName: null,
        reasoningEffort: null,
        toolConfirmations: {},
    });
    assert.deepEqual(cleared, {
        modelId: null,
        modelName: null,
        reasoningEffort: null,
        toolConfirmations: {},
    });
});

test("session-api 局部更新只发送显式提供的字段", async () => {
    const requests: Array<{url: string; body: Record<string, unknown>}> = [];
    const api = createSessionApi({
        fetch: async (input, init) => {
            requests.push({
                url: String(input),
                body: JSON.parse(String(init?.body ?? "{}")),
            });
            return new Response(JSON.stringify({
                id: "s1",
                title: "测试",
                agent_id: 1,
                model_id: 2,
                model_name: "mock-model",
                reasoning_effort: "high",
                tool_confirmations: {read: false, write: true, shell: true},
                archived: false,
                created_at: "2026-01-01T00:00:00Z",
                expires_at: null,
            }), {status: 200, headers: {"Content-Type": "application/json"}});
        },
    });
    await api.updateSession("s1", {reasoningEffort: "high"});
    assert.equal(requests.length, 1);
    assert.equal(requests[0].url, "/v1/ai/sessions/s1");
    assert.deepEqual(requests[0].body, {reasoning_effort: "high"});
    assert.equal("tool_confirmations" in requests[0].body, false);

    await api.updateSession("s1", {toolConfirmations: {write: false}});
    assert.deepEqual(requests[1].body, {tool_confirmations: {write: false}});
});

test("config-api 全局工具更新请求体只包含传入的变更项", async () => {
    const bodies: Array<Record<string, unknown>> = [];
    const api = createConfigApi({
        fetch: async (_input, init) => {
            bodies.push(JSON.parse(String(init?.body ?? "{}")));
            return new Response(JSON.stringify(tools), {
                status: 200,
                headers: {"Content-Type": "application/json"},
            });
        },
    });
    await api.updateTools({write: false});
    assert.deepEqual(bodies, [{tools: {write: false}}]);
});

test("config-api Agent 请求体不包含已迁移到设置引擎的 default_agent", async () => {
    const requests: Array<{url: string; method: string; body: Record<string, unknown>}> = [];
    const api = createConfigApi({
        fetch: async (input, init) => {
            const url = String(input);
            const method = init?.method ?? "GET";
            requests.push({
                url,
                method,
                body: init?.body ? JSON.parse(String(init.body)) : {},
            });
            const wire = {
                id: 7,
                name: "代码助手",
                avatar: "",
                system_prompt: "你是代码助手",
                model_id: 2,
                created_at: "2026-01-01T00:00:00Z",
                updated_at: "2026-01-01T00:00:00Z",
            };
            return new Response(JSON.stringify(method === "GET" ? [wire] : wire), {
                status: 200,
                headers: {"Content-Type": "application/json"},
            });
        },
    });

    const agents = await api.findAgents();
    assert.equal(agents.length, 1);
    assert.equal("defaultAgent" in agents[0], false);
    assert.equal(agents[0].modelId, 2);

    const created = await api.createAgent({
        name: "代码助手",
        avatar: "",
        systemPrompt: "你是代码助手",
        modelId: 2,
    });
    assert.equal("defaultAgent" in created, false);
    assert.deepEqual(requests[1], {
        url: "/v1/ai/agent-configs",
        method: "POST",
        body: {
            name: "代码助手",
            avatar: "",
            system_prompt: "你是代码助手",
            model_id: 2,
        },
    });

    await api.updateAgent(7, {
        name: "代码助手",
        avatar: "",
        systemPrompt: "你是代码助手",
        modelId: 2,
    });
    assert.deepEqual(requests[2], {
        url: "/v1/ai/agent-configs/7",
        method: "PUT",
        body: {
            name: "代码助手",
            avatar: "",
            system_prompt: "你是代码助手",
            model_id: 2,
        },
    });
    assert.equal("default_agent" in requests[1].body, false);
    assert.equal("default_agent" in requests[2].body, false);
});

test("thread-list-adapter 标题生成遇到首条消息尚未落库时自动重试", async () => {
    let calls = 0;
    const sessionApi = {
        generateSessionTitle: async () => {
            calls += 1;
            return {
                id: "s1",
                title: calls === 1 ? "新会话" : "自动标题",
                agentId: 1,
                createdAt: "2026-01-01T00:00:00Z",
                expiresAt: null,
            };
        },
    } as unknown as SessionApi;
    const adapter = createThreadListAdapter({sessionApi});
    const stream = await adapter.generateTitle("s1");
    assert.ok(stream);
    assert.equal(calls, 2);
});

test("thread-list-adapter 仅透传显式配置字段，不补全会话工具覆盖", async () => {
    const patches: Array<Record<string, unknown>> = [];
    const sessionApi = {
        findSessions: async () => ({total: 0, items: []}),
        createSession: async () => ({id: "s-new", title: "新会话", agentId: null, createdAt: "", expiresAt: null}),
        updateSession: async (_id: string, patch: Record<string, unknown>) => {
            patches.push(patch);
            return {id: "s-new", title: "新会话", agentId: null, createdAt: "", expiresAt: null};
        },
        deleteSession: async () => undefined,
        findSession: async () => ({id: "s-new", title: "新会话", agentId: null, createdAt: "", expiresAt: null}),
        generateSessionTitle: async () => ({id: "s-new", title: "标题", agentId: null, createdAt: "", expiresAt: null}),
    } as unknown as SessionApi;
    const adapter = createThreadListAdapter({
        sessionApi,
        getDraftConfig: () => ({
            agentId: 1,
            modelId: 2,
            modelName: "mock-model",
            reasoningEffort: "default",
            toolConfirmations: {write: false},
        }),
    });

    await adapter.updateCustom("s-new", {reasoningEffort: "high"});
    assert.deepEqual(patches[0], {reasoningEffort: "high"});
    assert.equal("toolConfirmations" in patches[0], false);

    await adapter.updateCustom("s-new", {toolConfirmations: {write: false}});
    assert.deepEqual(patches[1], {toolConfirmations: {write: false}});

    const initialized = await adapter.initialize("local-1");
    assert.equal(initialized.remoteId, "s-new");
});


test("settings-api 使用资源化 REST 路径与 scope_id 参数", async () => {
    const calls: Array<{url: string; method: string; body: unknown}> = [];
    const responseBody = (url: string, body?: Record<string, unknown>) => {
        if (url.endsWith("/definitions")) {
            return [{
                key: "agent.default_id",
                value_type: "LONG",
                description: "默认 Agent",
                default_value: null,
            }];
        }
        if (url.endsWith("/scopes")) {
            return [{name: "global", sort_order: 0, description: "全局"}];
        }
        if (url.includes("/resolved-values")) {
            return {
                values: {"agent.default_id": 7, "runtime.reasoning_effort": "high"},
                sources: {"agent.default_id": "global"},
            };
        }
        return {
            scope: {name: "session", id: "s1"},
            values: body?.values ?? {"agent.default_id": 3},
        };
    };
    const api = createSettingsApi({
        fetch: async (input, init) => {
            const url = String(input);
            const method = init?.method ?? "GET";
            calls.push({
                url,
                method,
                body: init?.body ? JSON.parse(String(init.body)) : undefined,
            });
            if (method === "DELETE") {
                return new Response(null, {status: 204});
            }
            return new Response(JSON.stringify(responseBody(url)), {
                status: 200,
                headers: {"Content-Type": "application/json"},
            });
        },
    });

    const definitions = await api.findDefinitions();
    assert.deepEqual(definitions, [{
        key: "agent.default_id",
        valueType: "LONG",
        description: "默认 Agent",
        defaultValue: null,
    }]);
    const scopes = await api.findScopes();
    assert.deepEqual(scopes, [{name: "global", sortOrder: 0, description: "全局"}]);
    const resolved = await api.resolve([
        GLOBAL_SCOPE,
        {name: "session", id: "s1"},
    ]);
    assert.equal(resolved.values["agent.default_id"], 7);
    assert.equal(resolved.sources["agent.default_id"], "global");

    const values = await api.findValues({name: "session", id: "s1"});
    assert.deepEqual(values, {
        scope: {name: "session", id: "s1"},
        values: {"agent.default_id": 3},
    });

    await api.patchValues(
        {name: "session", id: "s1"},
        {values: {"agent.default_id": 4}, clear: ["runtime.reasoning_effort"]},
    );
    await api.putValue({name: "session", id: "s1"}, "agent.default_id", 5);
    await api.deleteValue({name: "session", id: "s1"}, "tools.confirmations");

    assert.deepEqual(calls.map(call => `${call.method} ${call.url}`), [
        "GET /v1/ai/settings/ai/definitions",
        "GET /v1/ai/settings/ai/scopes",
        "GET /v1/ai/settings/ai/resolved-values?scope=global&scope_id=&scope=session&scope_id=s1",
        "GET /v1/ai/settings/ai/scopes/session/values?scope_id=s1",
        "PATCH /v1/ai/settings/ai/scopes/session/values?scope_id=s1",
        "PUT /v1/ai/settings/ai/scopes/session/values/agent.default_id?scope_id=s1",
        "DELETE /v1/ai/settings/ai/scopes/session/values/tools.confirmations?scope_id=s1",
    ]);
    assert.deepEqual(calls[4].body, {
        values: {"agent.default_id": 4},
        clear: ["runtime.reasoning_effort"],
    });
    assert.deepEqual(calls[5].body, {value: 5});
});

test("设置模型工具函数解析与归一化权限规则和模型引用", () => {
    assert.deepEqual(parseDefaultModelRef({
        config_id: 2,
        model_name: " gpt-5 ",
    }), {configId: 2, modelName: "gpt-5"});
    assert.deepEqual(parseDefaultModelRef("bad"), {configId: null, modelName: null});

    const rules = parsePermissionRules([
        {tool: " shell ", resource: "git *", effect: "ASK"},
        {tool: "", resource: "", effect: "bad"},
        null,
    ]);
    assert.deepEqual(rules, [{tool: "shell", resource: "git *", effect: "ask"}]);
    assert.deepEqual(normalizePermissionRule({
        tool: " ",
        resource: "",
        effect: "DENY",
    }), {tool: "*", resource: "*", effect: "deny"});
    assert.throws(() => normalizePermissionRule({tool: "x", effect: "maybe"}));

    const added = addPermissionRule(rules, {
        tool: "write",
        resource: "*",
        effect: "allow",
    });
    assert.equal(added.length, 2);
    const replaced = addPermissionRule(added, {
        tool: "read",
        resource: "*",
        effect: "deny",
    }, 0);
    assert.equal(replaced[0].tool, "read");
    assert.equal(replaced[0].effect, "deny");
    assert.equal(removePermissionRule(replaced, 0).length, 1);
    assert.equal(samePermissionRules(replaced, serializePermissionRules(replaced)), true);
    assert.equal(SETTING_KEYS.permissionRules, "permissions.rules");
});
