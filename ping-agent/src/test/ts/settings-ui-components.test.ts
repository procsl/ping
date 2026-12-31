import assert from "node:assert/strict";
import {test} from "node:test";
import {JSDOM} from "jsdom";

type ToolConfigView = {
    name: string;
    description: string;
    defaultRequiresConfirmation: boolean;
    requiresConfirmation: boolean;
};

const tools: ToolConfigView[] = [
    {name: "read", description: "读取", defaultRequiresConfirmation: false, requiresConfirmation: false},
    {name: "write", description: "写入", defaultRequiresConfirmation: true, requiresConfirmation: true},
    {name: "shell", description: "命令", defaultRequiresConfirmation: true, requiresConfirmation: true},
];

const agent = {
    id: 1,
    name: "编程助手",
    avatar: "",
    systemPrompt: "你是测试助手",
    modelId: 1,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:00:00Z",
};

async function withDom(run: (elements: {
    document: Document;
    window: Window;
    mount: (element: unknown) => Promise<{unmount: () => Promise<void>; container: HTMLElement}>;
    wait: (condition: () => boolean, timeout?: number) => Promise<void>;
    click: (element: Element | null) => Promise<void>;
    setValue: (element: Element | null, value: string) => Promise<void>;
}) => Promise<void>): Promise<void> {
    const dom = new JSDOM("<!doctype html><html><body></body></html>", {url: "http://localhost/"});
    const globalObject = globalThis as Record<string, unknown>;
    const saved = new Map<string, PropertyDescriptor | undefined>();
    const win = dom.window as unknown as Window & typeof globalThis;
    const requestAnimationFrame = (callback: FrameRequestCallback) => setTimeout(() => callback(0), 0);
    const cancelAnimationFrame = (id: number) => clearTimeout(id);
    win.requestAnimationFrame = requestAnimationFrame as typeof win.requestAnimationFrame;
    win.cancelAnimationFrame = cancelAnimationFrame as typeof win.cancelAnimationFrame;
    const values: Record<string, unknown> = {
        window: win,
        document: win.document,
        HTMLElement: win.HTMLElement,
        Element: win.Element,
        Node: win.Node,
        Event: win.Event,
        KeyboardEvent: win.KeyboardEvent,
        MouseEvent: win.MouseEvent,
        localStorage: win.localStorage,
        getComputedStyle: win.getComputedStyle.bind(win),
        requestAnimationFrame,
        cancelAnimationFrame,
        IS_REACT_ACT_ENVIRONMENT: true,
    };
    for (const [key, value] of Object.entries(values)) {
        saved.set(key, Object.getOwnPropertyDescriptor(globalObject, key));
        Object.defineProperty(globalObject, key, {
            value,
            configurable: true,
            writable: true,
        });
    }
    const containers: Array<{root: {unmount: () => Promise<void>}; container: HTMLElement}> = [];
    try {
        await run({
            document: win.document,
            window: win,
            async mount(element: unknown) {
                const {act} = await import("react");
                const {createRoot} = await import("react-dom/client");
                const container = win.document.createElement("div");
                win.document.body.appendChild(container);
                const root = createRoot(container);
                await act(async () => {
                    root.render(element as never);
                });
                const entry = {
                    container,
                    async unmount() {
                        await act(async () => {
                            root.unmount();
                        });
                        container.remove();
                    },
                };
                containers.push(entry);
                return entry;
            },
            async wait(condition: () => boolean, timeout = 2000) {
                const deadline = Date.now() + timeout;
                while (!condition()) {
                    if (Date.now() > deadline) {
                        throw new Error("等待 DOM 条件超时");
                    }
                    await new Promise(resolve => setTimeout(resolve, 10));
                }
            },
            async click(element: Element | null) {
                if (!element) {
                    throw new Error("要点击的元素不存在");
                }
                const {act} = await import("react");
                await act(async () => {
                    (element as HTMLElement).click();
                });
            },
            async setValue(element: Element | null, value: string) {
                if (!element) {
                    throw new Error("要修改的元素不存在");
                }
                const {act} = await import("react");
                await act(async () => {
                    const input = element as HTMLInputElement | HTMLSelectElement;
                    const prototype = Object.getPrototypeOf(input);
                    const descriptor = Object.getOwnPropertyDescriptor(prototype, "value");
                    if (descriptor?.set) {
                        descriptor.set.call(input, value);
                    } else {
                        input.value = value;
                    }
                    input.dispatchEvent(new win.Event("input", {bubbles: true}));
                    input.dispatchEvent(new win.Event("change", {bubbles: true}));
                });
            },
        });
    } finally {
        for (const entry of containers) {
            try {
                await entry.unmount();
            } catch {
            }
        }
        for (const [key, descriptor] of saved) {
            if (descriptor) {
                Object.defineProperty(globalObject, key, descriptor);
            } else {
                delete globalObject[key];
            }
        }
        dom.window.close();
    }
}

test("SessionConfigDialog 保存时仅提交相对全局默认的工具确认覆盖", async () => {
    await withDom(async ({document, mount, wait, click}) => {
        const {createElement: h} = await import("react");
        const SessionConfigDialog = (await import("../../main/js/src/app/SessionConfigDialog")).default;
        const savedInputs: Array<Record<string, unknown>> = [];
        const savedPayloads: Array<Record<string, unknown>> = [];
        const session = {
            id: "s1",
            title: "测试会话",
            agentId: 1,
            modelId: null,
            modelName: null,
            reasoningEffort: null,
            toolConfirmations: {read: false, write: true, shell: true},
            archived: false,
            createdAt: "2026-01-01T00:00:00Z",
            expiresAt: null,
        };
        const configApi = {
            findTools: async () => tools,
        };
        const sessionApi = {
            findSession: async () => session,
            updateSession: async () => session,
        };
        await mount(h(SessionConfigDialog, {
            open: true,
            session,
            agents: [agent],
            models: [],
            configApi,
            sessionApi,
            initialAgentId: 1,
            initialToolConfirmations: null,
            onClose: () => undefined,
            onSaveConfig: async (_id: string, input: Record<string, unknown>) => {
                savedInputs.push(input);
                return session;
            },
            onSaved: (saved: Record<string, unknown>) => savedPayloads.push(saved),
        }));
        await wait(() => document.querySelector('button[role="switch"][aria-label="read 调用前确认"]') !== null);
        await click(document.querySelector('button[role="switch"][aria-label="read 调用前确认"]'));
        const saveButton = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "保存");
        await click(saveButton ?? null);
        await wait(() => savedInputs.length === 1);
        assert.deepEqual(savedInputs[0].toolConfirmations, {read: true});
        assert.deepEqual(savedPayloads[0].toolConfirmations, {read: true});
    });
});

test("SessionConfigDialog 未修改配置时保存不提交更新", async () => {
    await withDom(async ({document, mount, wait, click}) => {
        const {createElement: h} = await import("react");
        const SessionConfigDialog = (await import("../../main/js/src/app/SessionConfigDialog")).default;
        const savedInputs: Array<Record<string, unknown>> = [];
        let closed = false;
        const session = {
            id: "s2",
            title: "测试会话",
            agentId: 1,
            modelId: null,
            modelName: null,
            reasoningEffort: null,
            toolConfirmations: {read: false, write: true, shell: true},
            archived: false,
            createdAt: "2026-01-01T00:00:00Z",
            expiresAt: null,
        };
        await mount(h(SessionConfigDialog, {
            open: true,
            session,
            agents: [agent],
            models: [],
            configApi: {findTools: async () => tools},
            sessionApi: {findSession: async () => session, updateSession: async () => session},
            initialAgentId: 1,
            initialToolConfirmations: null,
            onClose: () => {
                closed = true;
            },
            onSaveConfig: async (_id: string, input: Record<string, unknown>) => {
                savedInputs.push(input);
                return session;
            },
            onSaved: () => undefined,
        }));
        await wait(() => document.querySelector('button[role="switch"][aria-label="read 调用前确认"]') !== null);
        const saveButton = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "保存");
        await click(saveButton ?? null);
        await wait(() => closed);
        assert.equal(savedInputs.length, 0);
    });
});

test("ConfigDialog 全局工具页切换开关只更新被点击的工具", async () => {
    await withDom(async ({document, mount, wait, click}) => {
        const {createElement: h} = await import("react");
        const ConfigDialog = (await import("../../main/js/src/app/ConfigDialog")).default;
        const updates: Array<Record<string, boolean>> = [];
        const api = {
            findTools: async () => tools,
            updateTools: async (next: Record<string, boolean>) => {
                updates.push(next);
                return tools.map(tool => tool.name in next
                    ? {...tool, requiresConfirmation: next[tool.name]}
                    : tool);
            },
        };
        await mount(h(ConfigDialog, {
            open: true,
            api,
            fileApi: {},
            agents: [agent],
            models: [],
            onClose: () => undefined,
            onAgentsChanged: async () => undefined,
            onModelsChanged: async () => undefined,
        }));
        await wait(() => document.querySelector('button[aria-label="工具"]') !== null);
        await click(document.querySelector('button[aria-label="工具"]'));
        await wait(() => document.querySelector('button[role="switch"][aria-label="write 调用前确认"]') !== null);
        await click(document.querySelector('button[role="switch"][aria-label="write 调用前确认"]'));
        await wait(() => updates.length === 1);
        assert.deepEqual(updates[0], {write: false});
    });
});


test("SettingsDialog 权限面板新增并保存全局 permissions.rules", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const SettingsDialog = (await import("../../main/js/src/app/settings/SettingsDialog")).default;
        const stored: Record<string, unknown> = {};
        const writes: Array<{key: string; value: unknown}> = [];
        const settingsApi = {
            findDefinitions: async () => [],
            findScopes: async () => [],
            resolve: async () => ({values: {}, sources: {}}),
            findValues: async (scope: {name: string; id: string}) => ({
                scope,
                values: {...stored},
            }),
            patchValues: async (scope: {name: string; id: string}) => ({
                scope,
                values: {...stored},
            }),
            putValue: async (scope: {name: string; id: string}, key: string, value: unknown) => {
                stored[key] = value;
                writes.push({key, value});
                return {scope, values: {...stored}};
            },
            deleteValue: async (_scope: {name: string; id: string}, key: string) => {
                delete stored[key];
            },
        };
        const configApi = {
            findTools: async () => tools,
        };
        await mount(h(SettingsDialog, {
            open: true,
            configApi,
            settingsApi,
            fileApi: {},
            agents: [agent],
            models: [],
            initialSection: "permissions",
            onClose: () => undefined,
            onAgentsChanged: async () => undefined,
            onModelsChanged: async () => undefined,
        }));
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.trim() === "添加规则"));
        const addButton = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "添加规则");
        await click(addButton ?? null);
        await wait(() => document.querySelector('input[aria-label="规则工具"]') !== null);
        await setValue(document.querySelector('input[aria-label="规则工具"]'), "shell");
        await setValue(document.querySelector('input[aria-label="规则资源"]'), "git *");
        const denyButton = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "拒绝");
        await click(denyButton ?? null);
        const submit = document.querySelector('form button[type="submit"]');
        await click(submit);
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.trim() === "保存权限规则"));
        const save = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "保存权限规则");
        await click(save ?? null);
        await wait(() => writes.length === 1);
        assert.equal(writes[0].key, "permissions.rules");
        assert.deepEqual(writes[0].value, [{
            tool: "shell",
            resource: "git *",
            effect: "deny",
        }]);
    });
});

test("SettingsDialog 通用面板恢复默认时通过 clear 清除设置覆盖", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const SettingsDialog = (await import("../../main/js/src/app/settings/SettingsDialog")).default;
        const patches: Array<Record<string, unknown>> = [];
        const settingsApi = {
            findDefinitions: async () => [
                {
                    key: "agent.default_id",
                    valueType: "LONG",
                    description: "默认 Agent",
                    defaultValue: null,
                },
                {
                    key: "runtime.reasoning_effort",
                    valueType: "STRING",
                    description: "默认思考等级",
                    defaultValue: "default",
                },
            ],
            findScopes: async () => [],
            resolve: async () => ({values: {}, sources: {}}),
            findValues: async (scope: {name: string; id: string}) => ({
                scope,
                values: {
                    "agent.default_id": 1,
                    "runtime.reasoning_effort": "high",
                },
            }),
            patchValues: async (scope: {name: string; id: string}, patch: Record<string, unknown>) => {
                patches.push(patch);
                return {
                    scope,
                    values: {
                        "runtime.reasoning_effort": "high",
                    },
                };
            },
            putValue: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            deleteValue: async () => undefined,
        };
        const configApi = {
            findTools: async () => tools,
        };
        await mount(h(SettingsDialog, {
            open: true,
            configApi,
            settingsApi,
            fileApi: {},
            agents: [agent],
            models: [],
            initialSection: "general",
            onClose: () => undefined,
            onAgentsChanged: async () => undefined,
            onModelsChanged: async () => undefined,
        }));
        await wait(() => document.querySelector('select[aria-label="默认 Agent"]') !== null);
        await setValue(document.querySelector('select[aria-label="默认 Agent"]'), "");
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.trim() === "保存全局设置"));
        const save = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "保存全局设置");
        await click(save ?? null);
        await wait(() => patches.length === 1);
        assert.deepEqual(patches[0], {values: {}, clear: ["agent.default_id"]});
    });
});

test("SettingsDialog 移动端可从分类列表进入详情并返回", async () => {
    await withDom(async ({document, mount, wait, click}) => {
        const {createElement: h} = await import("react");
        const SettingsDialog = (await import("../../main/js/src/app/settings/SettingsDialog")).default;
        const settingsApi = {
            findDefinitions: async () => [],
            findScopes: async () => [],
            resolve: async () => ({values: {}, sources: {}}),
            findValues: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            patchValues: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            putValue: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            deleteValue: async () => undefined,
        };
        await mount(h(SettingsDialog, {
            open: true,
            configApi: {findTools: async () => tools},
            settingsApi,
            fileApi: {},
            agents: [agent],
            models: [],
            initialSection: "general",
            onClose: () => undefined,
            onAgentsChanged: async () => undefined,
            onModelsChanged: async () => undefined,
        }));
        await wait(() => document.querySelector('button[aria-label="Agent"]') !== null);
        const aside = document.querySelector("aside");
        assert.ok(aside);
        assert.equal(aside.className.split(/\s+/).includes("hidden"), false);
        await click(document.querySelector('button[aria-label="Agent"]'));
        await wait(() => aside.className.split(/\s+/).includes("hidden")
            && document.querySelector('button[aria-label="返回设置分类"]') !== null);
        assert.equal([...document.querySelectorAll("h3")]
            .some(element => element.textContent?.trim() === "Agent"), true);
        await click(document.querySelector('button[aria-label="返回设置分类"]'));
        await wait(() => !aside.className.split(/\s+/).includes("hidden"));
    });
});

test("SettingsDialog 工具面板支持搜索、展开描述与即时切换", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const SettingsDialog = (await import("../../main/js/src/app/settings/SettingsDialog")).default;
        const updates: Array<Record<string, boolean>> = [];
        const configApi = {
            findTools: async () => tools,
            updateTools: async (next: Record<string, boolean>) => {
                updates.push(next);
                return tools.map(tool => tool.name in next
                    ? {...tool, requiresConfirmation: next[tool.name]}
                    : tool);
            },
        };
        const settingsApi = {
            findDefinitions: async () => [],
            findScopes: async () => [],
            resolve: async () => ({values: {}, sources: {}}),
            findValues: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            patchValues: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            putValue: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            deleteValue: async () => undefined,
        };
        await mount(h(SettingsDialog, {
            open: true,
            configApi,
            settingsApi,
            fileApi: {},
            agents: [agent],
            models: [],
            initialSection: "tools",
            onClose: () => undefined,
            onAgentsChanged: async () => undefined,
            onModelsChanged: async () => undefined,
        }));
        await wait(() => document.querySelector('input[aria-label="搜索工具"]') !== null);
        await setValue(document.querySelector('input[aria-label="搜索工具"]'), "write");
        await wait(() => document.querySelector('button[aria-label="write 调用前确认"]') !== null
            && document.querySelector('button[aria-label="read 调用前确认"]') === null);
        await click(document.querySelector('button[aria-label="展开 write 描述"]'));
        await wait(() => document.querySelector('button[aria-label="收起 write 描述"]') !== null);
        assert.equal(document.body.textContent?.includes("默认行为：调用前确认"), true);
        await click(document.querySelector('button[aria-label="write 调用前确认"]'));
        await wait(() => updates.length === 1);
        assert.deepEqual(updates[0], {write: false});
    });
});

test("SessionConfigDialog 可恢复模型、思考等级、工具与权限覆盖到继承", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const SessionConfigDialog = (await import("../../main/js/src/app/SessionConfigDialog")).default;
        const savedInputs: Array<Record<string, unknown>> = [];
        const deleted: Array<{scope: {name: string; id: string}; key: string}> = [];
        const session = {
            id: "s3",
            title: "会话覆盖测试",
            agentId: 1,
            modelId: 20,
            modelName: "o3",
            reasoningEffort: "low",
            toolConfirmations: {read: true, write: true, shell: true},
            archived: false,
            createdAt: "2026-01-01T00:00:00Z",
            expiresAt: null,
        };
        const models = [
            {
                id: 10,
                name: "默认供应商",
                baseUrl: "http://127.0.0.1:3425",
                model: "gpt-5",
                temperature: null,
                apiKeyMasked: "",
                hasApiKey: false,
                createdAt: "2026-01-01T00:00:00Z",
                updatedAt: "2026-01-01T00:00:00Z",
            },
            {
                id: 20,
                name: "推理供应商",
                baseUrl: "http://127.0.0.1:3425",
                model: "o3",
                temperature: null,
                apiKeyMasked: "",
                hasApiKey: false,
                createdAt: "2026-01-01T00:00:00Z",
                updatedAt: "2026-01-01T00:00:00Z",
            },
        ];
        const settingsApi = {
            findDefinitions: async () => [],
            findScopes: async () => [],
            resolve: async () => ({
                values: {
                    "agent.default_id": 1,
                    "model.default_ref": {config_id: 10, model_name: "gpt-5"},
                    "runtime.reasoning_effort": "high",
                },
                sources: {},
            }),
            findValues: async (scope: {name: string; id: string}) => ({
                scope,
                values: scope.name === "global"
                    ? {"permissions.rules": [{tool: "shell", resource: "git *", effect: "deny"}]}
                    : {
                        "model.default_ref": {config_id: 20, model_name: "o3"},
                        "runtime.reasoning_effort": "low",
                        "tools.confirmations": {read: true},
                        "permissions.rules": [{tool: "write", resource: "*", effect: "allow"}],
                    },
            }),
            patchValues: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            putValue: async (scope: {name: string; id: string}) => ({scope, values: {}}),
            deleteValue: async (scope: {name: string; id: string}, key: string) => {
                deleted.push({scope, key});
            },
        };
        let closed = false;
        await mount(h(SessionConfigDialog, {
            open: true,
            session,
            agents: [agent],
            models,
            configApi: {findTools: async () => tools},
            sessionApi: {
                findSession: async () => session,
                updateSession: async () => session,
            },
            settingsApi,
            initialAgentId: 1,
            initialToolConfirmations: null,
            onClose: () => {
                closed = true;
            },
            onSaveConfig: async (_id: string, input: Record<string, unknown>) => {
                savedInputs.push(input);
                return session;
            },
            onSaved: () => undefined,
        }));
        await wait(() => (document.querySelector('select[aria-label="会话模型"]') as HTMLSelectElement | null)?.value === "20");
        assert.equal(document.body.textContent?.includes("全局继承规则（1）"), true);
        assert.equal(document.querySelector('button[aria-label="删除规则 write *"]') !== null, true);
        await setValue(document.querySelector('select[aria-label="会话模型"]'), "inherit");
        await setValue(document.querySelector('select[aria-label="会话思考等级"]'), "inherit");
        await click(document.querySelector('button[aria-label="恢复 read 继承全局默认"]'));
        await click(document.querySelector('button[aria-label="删除规则 write *"]'));
        const save = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "保存");
        await click(save ?? null);
        await wait(() => savedInputs.length === 1 && deleted.length === 1 && closed);
        assert.deepEqual(savedInputs[0], {
            modelId: null,
            modelName: null,
            reasoningEffort: null,
            toolConfirmations: {},
        });
        assert.equal("agentId" in savedInputs[0], false);
        assert.deepEqual(deleted[0], {
            scope: {name: "session", id: "s3"},
            key: "permissions.rules",
        });
    });
});

test("ProviderPanel 新建供应商时拉取模型并保存默认模型", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const ProviderPanel = (await import("../../main/js/src/app/settings/panels/ProviderPanel")).default;
        const createdInputs: Array<Record<string, unknown>> = [];
        const fetched: Array<Record<string, unknown>> = [];
        let refreshed = 0;
        const api = {
            fetchProviderModels: async (input: Record<string, unknown>) => {
                fetched.push(input);
                return [
                    {id: "gpt-4o", name: "GPT-4o"},
                    {id: "gpt-4o-mini", name: "GPT-4o Mini"},
                ];
            },
            createModel: async (input: Record<string, unknown>) => {
                createdInputs.push(input);
                return {
                    id: 9,
                    name: input.name,
                    baseUrl: input.baseUrl,
                    model: input.model,
                    temperature: null,
                    apiKeyMasked: "",
                    hasApiKey: false,
                    createdAt: "2026-01-01T00:00:00Z",
                    updatedAt: "2026-01-01T00:00:00Z",
                };
            },
        };
        await mount(h(ProviderPanel, {
            api,
            models: [],
            onModelsChanged: async () => {
                refreshed += 1;
            },
        }));
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.trim() === "新建供应商"));
        const create = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "新建供应商");
        await click(create ?? null);
        await wait(() => document.querySelector('input[aria-label="供应商名称"]') !== null);
        await setValue(document.querySelector('input[aria-label="供应商名称"]'), "测试供应商");
        await setValue(document.querySelector('input[aria-label="接口地址"]'), "http://127.0.0.1:3425");
        const fetchButton = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "拉取模型");
        await click(fetchButton ?? null);
        await wait(() => (document.querySelector('input[role="combobox"]') as HTMLInputElement | null)?.value === "GPT-4o");
        const save = [...document.querySelectorAll('form button[type="submit"]')]
            .find(button => button.textContent?.trim() === "保存");
        await click(save ?? null);
        await wait(() => createdInputs.length === 1 && refreshed === 1);
        assert.deepEqual(fetched[0], {
            baseUrl: "http://127.0.0.1:3425",
            apiKey: "",
            configId: null,
        });
        assert.deepEqual(createdInputs[0], {
            name: "测试供应商",
            baseUrl: "http://127.0.0.1:3425",
            model: "gpt-4o",
            apiKey: "",
            temperature: null,
        });
    });
});

test("AgentPanel 新建 Agent 时通过全局设置写入默认 Agent", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const AgentPanel = (await import("../../main/js/src/app/settings/panels/AgentPanel")).default;
        const createdInputs: Array<Record<string, unknown>> = [];
        const settingCalls: Array<{key: string; value: unknown}> = [];
        let refreshed = 0;
        const settingsApi = {
            resolve: async () => ({values: {}, sources: {}}),
            putValue: async (_scope: unknown, key: string, value: unknown) => {
                settingCalls.push({key, value});
                return {scope: {name: "global", id: ""}, values: {[key]: value}};
            },
            deleteValue: async () => undefined,
        };
        const api = {
            createAgent: async (input: Record<string, unknown>) => {
                createdInputs.push(input);
                return {
                    id: 3,
                    ...input,
                    avatar: input.avatar ?? "",
                    systemPrompt: input.systemPrompt ?? "",
                    modelId: input.modelId ?? null,
                    createdAt: "2026-01-02T00:00:00Z",
                    updatedAt: "2026-01-02T00:00:00Z",
                };
            },
        };
        await mount(h(AgentPanel, {
            api,
            settingsApi,
            fileApi: {},
            agents: [agent],
            models: [],
            onAgentsChanged: async () => {
                refreshed += 1;
            },
        }));
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.includes("新建 Agent")));
        const createButton = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.includes("新建 Agent"));
        await click(createButton ?? null);
        await wait(() => document.querySelector("form input") !== null);
        await setValue(document.querySelector("form input"), "新助手");
        await click(document.querySelector('form input[type="checkbox"]'));
        const save = [...document.querySelectorAll('form button[type="submit"]')]
            .find(button => button.textContent?.trim() === "保存");
        await click(save ?? null);
        await wait(() => createdInputs.length === 1 && refreshed === 1);
        assert.equal("defaultAgent" in createdInputs[0], false);
        assert.deepEqual(settingCalls, [{key: "agent.default_id", value: 3}]);
    });
});

test("AgentPanel 从全局设置读取默认标记", async () => {
    await withDom(async ({document, mount, wait}) => {
        const {createElement: h} = await import("react");
        const AgentPanel = (await import("../../main/js/src/app/settings/panels/AgentPanel")).default;
        const settingsApi = {
            resolve: async () => ({
                values: {"agent.default_id": 1},
                sources: {"agent.default_id": "global"},
            }),
            putValue: async () => ({scope: {name: "global", id: ""}, values: {}}),
            deleteValue: async () => undefined,
        };
        await mount(h(AgentPanel, {
            api: {},
            settingsApi,
            fileApi: {},
            agents: [agent],
            models: [],
            onAgentsChanged: async () => undefined,
        }));
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.includes("编程助手")
                && button.textContent?.includes("默认")));
    });
});

test("AgentPanel 编辑详情时保存模型与默认 Agent 设置", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const AgentPanel = (await import("../../main/js/src/app/settings/panels/AgentPanel")).default;
        const updates: Array<{id: number; input: Record<string, unknown>}> = [];
        const settingCalls: string[] = [];
        let refreshed = 0;
        const settingsApi = {
            resolve: async () => ({
                values: {"agent.default_id": 1},
                sources: {"agent.default_id": "global"},
            }),
            putValue: async (_scope: unknown, key: string, value: unknown) => {
                settingCalls.push(`put:${key}:${String(value)}`);
                return {scope: {name: "global", id: ""}, values: {}};
            },
            deleteValue: async (_scope: unknown, key: string) => {
                settingCalls.push(`delete:${key}`);
            },
        };
        const api = {
            updateAgent: async (id: number, input: Record<string, unknown>) => {
                updates.push({id, input});
                return {
                    ...agent,
                    ...input,
                    updatedAt: "2026-01-02T00:00:00Z",
                };
            },
        };
        const models = [
            {
                id: 1,
                name: "默认供应商",
                baseUrl: "http://127.0.0.1:3425",
                model: "gpt-5",
                temperature: null,
                apiKeyMasked: "",
                hasApiKey: false,
                createdAt: "2026-01-01T00:00:00Z",
                updatedAt: "2026-01-01T00:00:00Z",
            },
            {
                id: 2,
                name: "推理供应商",
                baseUrl: "http://127.0.0.1:3425",
                model: "o3",
                temperature: null,
                apiKeyMasked: "",
                hasApiKey: false,
                createdAt: "2026-01-01T00:00:00Z",
                updatedAt: "2026-01-01T00:00:00Z",
            },
        ];
        await mount(h(AgentPanel, {
            api,
            settingsApi,
            fileApi: {},
            agents: [agent],
            models,
            onAgentsChanged: async () => {
                refreshed += 1;
            },
        }));
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.includes("编程助手")));
        const item = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.includes("编程助手"));
        await click(item ?? null);
        await wait(() => (document.querySelector('form input') as HTMLInputElement | null)?.value === "编程助手");
        await setValue(document.querySelector("form select"), "2");
        await click(document.querySelector('form input[type="checkbox"]'));
        const save = [...document.querySelectorAll('form button[type="submit"]')]
            .find(button => button.textContent?.trim() === "保存");
        await click(save ?? null);
        await wait(() => updates.length === 1 && refreshed === 1);
        assert.equal(updates[0].id, 1);
        assert.equal(updates[0].input.modelId, 2);
        assert.equal("defaultAgent" in updates[0].input, false);
        assert.deepEqual(settingCalls, ["delete:agent.default_id"]);
    });
});

test("SettingsDialog 工作区面板加载并保存代理与工作区配置", async () => {
    await withDom(async ({document, mount, wait, click, setValue}) => {
        const {createElement: h} = await import("react");
        const SettingsDialog = (await import("../../main/js/src/app/settings/SettingsDialog")).default;
        const savedProxies: unknown[] = [];
        const savedWorkspaces: unknown[] = [];
        const catalog = {
            items: [{id: "local-default", name: "默认本地工作区", type: "local", config: {root: "/tmp"}}],
            defaultId: "local-default",
            sshProfiles: [],
            proxies: [],
        };
        const workspaceApi = {
            findCatalog: async () => catalog,
            saveProxies: async (items: unknown[]) => { savedProxies.push(items); return catalog; },
            saveSshProfiles: async () => catalog,
            saveDefinitions: async (items: unknown[]) => { savedWorkspaces.push(items); return catalog; },
            testConnection: async () => ({success: true, message: "ok", latencyMs: 1}),
        };
        await mount(h(SettingsDialog, {
            open: true,
            configApi: {},
            settingsApi: {findDefinitions: async () => []},
            fileApi: {},
            agents: [agent],
            models: [],
            initialSection: "workspaces",
            workspaceApi,
            onClose: () => undefined,
            onAgentsChanged: async () => undefined,
            onModelsChanged: async () => undefined,
        }));
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.trim() === "添加代理"));
        const addProxy = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "添加代理");
        await click(addProxy ?? null);
        await wait(() => document.querySelector('input[aria-label="代理地址-0"]') !== null);
        await setValue(document.querySelector('input[aria-label="代理地址-0"]'), "127.0.0.1");
        const saveProxy = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "保存代理配置");
        await click(saveProxy ?? null);
        await wait(() => savedProxies.length === 1);
        const firstBatch = savedProxies[0] as Array<{host: string; type: string}>;
        assert.equal(firstBatch[0].host, "127.0.0.1");
        assert.equal(firstBatch[0].type, "http");
        assert.equal(savedWorkspaces.length, 0);
    });
});
