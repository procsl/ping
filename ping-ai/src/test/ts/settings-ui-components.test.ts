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
    defaultAgent: true,
    createdAt: "2026-01-01T00:00:00Z",
    updatedAt: "2026-01-01T00:00:00Z",
};

async function withDom(run: (elements: {
    document: Document;
    window: Window;
    mount: (element: unknown) => Promise<{unmount: () => Promise<void>; container: HTMLElement}>;
    wait: (condition: () => boolean, timeout?: number) => Promise<void>;
    click: (element: Element | null) => Promise<void>;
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

test("SessionConfigDialog 未修改工具确认时提交空覆盖集合", async () => {
    await withDom(async ({document, mount, wait, click}) => {
        const {createElement: h} = await import("react");
        const SessionConfigDialog = (await import("../../main/js/src/app/SessionConfigDialog")).default;
        const savedInputs: Array<Record<string, unknown>> = [];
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
            onClose: () => undefined,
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
        await wait(() => savedInputs.length === 1);
        assert.deepEqual(savedInputs[0].toolConfirmations, {});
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
        await wait(() => [...document.querySelectorAll("button")]
            .some(button => button.textContent?.trim() === "工具"));
        const toolsTab = [...document.querySelectorAll("button")]
            .find(button => button.textContent?.trim() === "工具");
        await click(toolsTab ?? null);
        await wait(() => document.querySelector('button[role="switch"][aria-label="write 调用前确认"]') !== null);
        await click(document.querySelector('button[role="switch"][aria-label="write 调用前确认"]'));
        await wait(() => updates.length === 1);
        assert.deepEqual(updates[0], {write: false});
    });
});
