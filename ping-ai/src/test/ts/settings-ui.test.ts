import assert from "node:assert/strict";
import {test} from "node:test";
import {
    mergeSessionUpdate,
    sessionToolOverrides,
    toolToggleUpdate,
} from "../../main/js/src/app/settingsUi";
import {createConfigApi} from "../../main/js/src/sdk/config-api";
import {createSessionApi} from "../../main/js/src/sdk/session-api";
import {createThreadListAdapter} from "../../main/js/src/sdk/thread-list-adapter";
import type {SessionApi} from "../../main/js/src/sdk/session-api";
import type {ToolConfigView} from "../../main/js/src/sdk/types";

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

test("会话配置合并不会把已生效工具确认固化到会话覆盖", () => {
    const current = {
        agentId: 1,
        modelId: 2,
        modelName: "mock-model",
        reasoningEffort: "low",
        toolConfirmations: {read: false, write: true, shell: true},
    };
    const reasoningOnly = mergeSessionUpdate(current, {reasoningEffort: "high"});
    assert.equal(reasoningOnly.agentId, 1);
    assert.equal(reasoningOnly.modelId, 2);
    assert.equal(reasoningOnly.modelName, "mock-model");
    assert.equal(reasoningOnly.reasoningEffort, "high");
    assert.equal("toolConfirmations" in reasoningOnly, false);

    const explicit = mergeSessionUpdate(current, {
        agentId: 3,
        toolConfirmations: {write: false},
    });
    assert.equal(explicit.agentId, 3);
    assert.deepEqual(explicit.toolConfirmations, {write: false});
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
