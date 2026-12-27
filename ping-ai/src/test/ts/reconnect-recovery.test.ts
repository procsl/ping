import assert from "node:assert/strict";
import {test} from "node:test";
import {ChannelWebSocketHandler} from "../../main/ts/channel-client";
import {ChannelResponseError, type Channel, type ChannelResponse} from "../../main/js/src/sdk/channel";
import type {SessionApi} from "../../main/js/src/sdk/session-api";
import {SessionManager} from "../../main/js/src/sdk/session-manager";
import type {MessageView} from "../../main/js/src/sdk/types";

type SocketListener = (event: {data?: unknown}) => void;

class FakeWebSocket {
    readyState = 0;
    readonly sent: string[] = [];
    private readonly listeners = new Map<string, SocketListener[]>();

    constructor(readonly url: string) {
    }

    addEventListener(type: string, listener: SocketListener): void {
        const list = this.listeners.get(type) ?? [];
        list.push(listener);
        this.listeners.set(type, list);
    }

    send(data: string): void {
        this.sent.push(data);
    }

    close(): void {
        if (this.readyState === 3) return;
        this.readyState = 3;
        this.emit("close", {});
    }

    open(): void {
        this.readyState = 1;
        this.emit("open", {});
    }

    serverClose(): void {
        this.readyState = 3;
        this.emit("close", {code: 1006});
    }

    serverCloseWithCode(code: number): void {
        this.readyState = 3;
        this.emit("close", {code});
    }

    serverMessage(frame: unknown): void {
        this.emit("message", {data: JSON.stringify(frame)});
    }

    private emit(type: string, event: {data?: unknown}): void {
        for (const listener of this.listeners.get(type) ?? []) {
            listener(event);
        }
    }
}

async function waitFor(condition: () => boolean, timeoutMs = 2000): Promise<void> {
    const deadline = Date.now() + timeoutMs;
    while (!condition()) {
        if (Date.now() > deadline) {
            throw new Error("等待条件超时");
        }
        await new Promise(resolve => setTimeout(resolve, 5));
    }
}

function frame(requestId: string, body: unknown, finalFrame = false, status = 200) {
    return {
        frame_type: "response",
        response_id: requestId,
        path: "/test",
        headers: {status_code: status, is_final: finalFrame},
        body,
    };
}

test("WebSocket 意外断开后唤醒挂起流并自动重连新连接", async () => {
    const sockets: FakeWebSocket[] = [];
    const handler = new ChannelWebSocketHandler("ws://test/v1/channel/ai", undefined, {
        reconnectDelayMs: 10,
        maxReconnectDelayMs: 30,
        webSocketFactory: url => {
            const socket = new FakeWebSocket(url);
            sockets.push(socket);
            return socket as unknown as WebSocket;
        },
    });

    try {
        sockets[0].open();
        await handler.open();

        const received: unknown[] = [];
        const outcomePromise = (async () => {
            try {
                for await (const item of handler.requester().stream("POST", "/test/stream")) {
                    received.push(item.body);
                }
                return {bodies: received, error: null as string | null};
            } catch (error) {
                return {bodies: received, error: (error as Error).message};
            }
        })();

        await waitFor(() => sockets[0].sent.length === 1);
        const requestId = JSON.parse(sockets[0].sent[0]).request_id as string;
        sockets[0].serverMessage(frame(requestId, "chunk-1"));
        await waitFor(() => received.length === 1);
        sockets[0].serverClose();

        const outcome = await outcomePromise;
        assert.deepEqual(outcome.bodies, ["chunk-1"]);
        assert.match(outcome.error ?? "", /WebSocket/);

        await waitFor(() => sockets.length >= 2);
        sockets[1].open();
        await handler.open();
        assert.notEqual(sockets[1], sockets[0]);

        const requestPromise = handler.requester().request("POST", "/test/echo", {value: 1});
        await waitFor(() => sockets[1].sent.length > 0);
        const secondId = JSON.parse(sockets[1].sent.at(-1)!).request_id as string;
        sockets[1].serverMessage(frame(secondId, {ok: true}, true));
        assert.deepEqual(await requestPromise, {ok: true});
    } finally {
        handler.close();
    }
});

test("主动 close 停止自动重连，之后 open 仍可重新建立连接", async () => {
    const sockets: FakeWebSocket[] = [];
    const handler = new ChannelWebSocketHandler("ws://test/v1/channel/ai", undefined, {
        reconnectDelayMs: 5,
        maxReconnectDelayMs: 10,
        webSocketFactory: url => {
            const socket = new FakeWebSocket(url);
            sockets.push(socket);
            return socket as unknown as WebSocket;
        },
    });

    sockets[0].open();
    await handler.open();
    handler.close();

    await new Promise(resolve => setTimeout(resolve, 40));
    assert.equal(sockets.length, 1);

    const reopened = handler.open();
    assert.equal(sockets.length, 2);
    sockets[1].open();
    await reopened;
    handler.close();
});

test("未建立成功的旧连接队列帧不会在重连后幽灵发送", async () => {
    const sockets: FakeWebSocket[] = [];
    const handler = new ChannelWebSocketHandler("ws://test/v1/channel/ai", undefined, {
        reconnectDelayMs: 5,
        maxReconnectDelayMs: 20,
        webSocketFactory: url => {
            const socket = new FakeWebSocket(url);
            sockets.push(socket);
            return socket as unknown as WebSocket;
        },
    });

    try {
        const pending = handler.requester().request("POST", "/v1/ai/sessions/s1/messages", {text: "hi"});
        const rejected = assert.rejects(pending, /WebSocket/);
        await waitFor(() => sockets.length === 1);
        sockets[0].serverClose();
        await rejected;

        await waitFor(() => sockets.length >= 2);
        sockets[1].open();
        await handler.open();
        await new Promise(resolve => setTimeout(resolve, 10));
        assert.equal(sockets[1].sent.length, 0);
    } finally {
        handler.close();
    }
});

type StreamScript = (path: string, body: unknown) => AsyncGenerator<ChannelResponse>;

function channelOf(script: StreamScript, openImpl?: () => Promise<void>): Channel & {requests: string[]} {
    const requests: string[] = [];
    return {
        requests,
        open: openImpl ?? (async () => undefined),
        request: async (_method, path) => {
            requests.push(path);
            return {};
        },
        stream: (method, path, body) => script(path, body),
        close: () => undefined,
    };
}

function streamFrames(events: unknown[], error?: unknown): AsyncGenerator<ChannelResponse> {
    return (async function* () {
        for (const event of events) {
            yield {
                responseId: "r1",
                path: "/test",
                headers: {status_code: 206, is_final: false},
                body: event,
            };
        }
        if (error !== undefined) {
            throw error;
        }
        yield {
            responseId: "r1",
            path: "/test",
            headers: {status_code: 200, is_final: true},
            body: null,
        };
    })();
}

function textEvent(text: string) {
    return {type: "llm.text.delta", payload: {text}};
}

function createApi(overrides: Partial<SessionApi>): SessionApi {
    return {
        findSessions: async () => ({total: 0, items: []}),
        createSession: async () => ({id: "s1", title: "新会话", agentId: null, createdAt: "", expiresAt: null}),
        updateSession: async (id: string, patch: Record<string, unknown> = {}) => ({
            id, title: (patch.title as string) ?? "新会话",
            agentId: (patch.agentId as number | null) ?? null,
            modelId: (patch.modelId as number | null) ?? null,
            createdAt: "", expiresAt: null,
        }),
        findSession: async () => ({id: "s1", title: "新会话", agentId: null, createdAt: "", expiresAt: null}),
        deleteSession: async () => undefined,
        state: async () => ({status: "IDLE"}),
        findMessages: async () => [],
        reorderMessages: async () => [],
        updateMessageStatus: async () => [],
        removeMessage: async () => [],
        ...overrides,
    };
}

test("会话流中断后直接通过消息与状态查询恢复，不调 /resume 也不重发消息", async () => {
    const paths: string[] = [];
    let stateCalls = 0;
    const channel = channelOf((path) => {
        paths.push(path);
        return streamFrames([textEvent("你好")], new Error("WebSocket 已关闭"));
    });
    const api = createApi({
        state: async () => {
            stateCalls++;
            return stateCalls === 1
                ? {status: "IDLE"}
                : {status: "IDLE", stopReason: "END_TURN"};
        },
        findMessages: async () => [
            {type: "user", text: "测试"},
            {type: "assistant", text: "你好世界", parts: [{type: "text", text: "你好世界"}]},
        ] as MessageView[],
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5});

    try {
        await manager.chat("s1", "测试");
        assert.deepEqual(paths, ["/v1/ai/sessions/s1/messages"]);
        const snapshot = manager.getSnapshot();
        assert.equal(snapshot.reconnecting, false);
        assert.equal(snapshot.running, false);
        assert.equal(snapshot.error, null);
        assert.deepEqual(snapshot.messages.map(m => [m.role, m.text]), [
            ["user", "测试"],
            ["assistant", "你好世界"],
        ]);
        assert.equal(snapshot.messages[1].status, "complete");
    } finally {
        manager.close();
    }
});

test("通道重连持续失败时可通过 HTTP 历史与状态恢复完成消息", async () => {
    let openCalls = 0;
    const channel = channelOf(
        () => streamFrames([textEvent("部分")], new Error("WebSocket 已关闭")),
        async () => {
            openCalls++;
            if (openCalls > 1) {
                throw new Error("通道仍离线");
            }
        },
    );
    const api = createApi({
        state: async () => ({status: "IDLE", stopReason: "END_TURN"}),
        findMessages: async () => [
            {type: "user", text: "问题"},
            {type: "assistant", text: "完整答案", parts: [{type: "text", text: "完整答案"}]},
        ] as MessageView[],
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5});

    try {
        await manager.chat("s1", "问题");
        const snapshot = manager.getSnapshot();
        assert.equal(snapshot.running, false);
        assert.equal(snapshot.reconnecting, false);
        assert.deepEqual(snapshot.messages.map(m => [m.role, m.text]), [
            ["user", "问题"],
            ["assistant", "完整答案"],
        ]);
    } finally {
        manager.close();
    }
});

test("恢复时服务端在等待审批则还原审批卡片且不标记完成", async () => {
    const channel = channelOf(path => path.endsWith("/resume")
        ? streamFrames([])
        : streamFrames([textEvent("待确认")], new Error("连接断开")));
    const api = createApi({
        state: async () => ({
            status: "IDLE",
            stopReason: "REQUIRES_ACTION",
            pendingApproval: {
                questionId: "q-1",
                toolCalls: [{key: "c1", name: "shell", arguments: "{}", awaitingDecision: true}],
            },
        }),
        findMessages: async () => [
            {type: "user", text: "执行命令"},
            {type: "assistant", text: "待确认"},
        ] as MessageView[],
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5});

    try {
        await manager.chat("s1", "执行命令");
        const snapshot = manager.getSnapshot();
        assert.equal(snapshot.pendingApproval?.questionId, "q-1");
        assert.equal(snapshot.running, false);
        assert.equal(snapshot.reconnecting, false);
        assert.equal(snapshot.messages.at(-1)?.status, "running");
    } finally {
        manager.close();
    }
});

test("后端返回业务错误帧时不进入重连死循环", async () => {
    const paths: string[] = [];
    const channel = channelOf(path => {
        paths.push(path);
        return (async function* () {
            yield {
                responseId: "r1",
                path,
                headers: {status_code: 409, is_final: true},
                body: {error_code: "AGENT_BUSY", error_message: "会话正在运行中"},
            };
        })();
    });
    const manager = new SessionManager({
        api: createApi({}),
        channel,
        reconnectIntervalMs: 5,
    });

    try {
        await manager.chat("s1", "并发");
        assert.deepEqual(paths, ["/v1/ai/sessions/s1/messages"]);
        assert.ok(manager.getSnapshot().messages.some(m =>
            m.role === "error" && m.text === "会话正在运行中"));
        assert.equal(manager.getSnapshot().running, false);
    } finally {
        manager.close();
    }
});

test("本地切换会话中断消费时不向后端发送取消请求", async () => {
    let release!: () => void;
    const gate = new Promise<void>(resolve => {
        release = resolve;
    });
    let firstDelivered = false;
    const channel = channelOf(path => (async function* () {
        if (path.endsWith("/messages")) {
            yield {
                responseId: "r1",
                path,
                headers: {status_code: 206, is_final: false},
                body: textEvent("第一段"),
            };
            firstDelivered = true;
            await gate;
            yield {
                responseId: "r1",
                path,
                headers: {status_code: 200, is_final: true},
                body: null,
            };
        }
    })());
    const api = createApi({
        findMessages: async (id: string) => id === "s2"
            ? [{type: "user", text: "另一个会话"}] as MessageView[]
            : [],
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5});

    try {
        const running = manager.chat("s1", "不要取消我");
        await waitFor(() => firstDelivered);
        await manager.loadSession("s2");
        release();
        await running;

        assert.equal(channel.requests.some(p => p.endsWith("/cancel")), false);
        assert.equal(manager.getSnapshot().sessionId, "s2");
        assert.deepEqual(manager.getSnapshot().messages.map(m => m.text), ["另一个会话"]);
    } finally {
        release();
        manager.close();
    }
});

test("应用层心跳保活，收不到 pong 时判定半开连接死亡并重连", async () => {
    const sockets: FakeWebSocket[] = [];
    const states: string[] = [];
    const handler = new ChannelWebSocketHandler("ws://test", undefined, {
        reconnectDelayMs: 10,
        reconnectJitter: 0,
        heartbeatIntervalMs: 30,
        heartbeatTimeoutMs: 40,
        webSocketFactory: url => {
            const socket = new FakeWebSocket(url);
            sockets.push(socket);
            return socket as unknown as WebSocket;
        },
    });
    handler.onConnectionStateChange(state => {
        states.push(state);
    });

    try {
        sockets[0].open();
        await handler.open();
        await waitFor(() => sockets[0].sent.some(s => JSON.parse(s).frame_type === "ping"));
        const firstPing = sockets[0].sent
            .map(s => JSON.parse(s))
            .find(f => f.frame_type === "ping");
        sockets[0].serverMessage({frame_type: "pong", ts: firstPing.ts});
        await new Promise(resolve => setTimeout(resolve, 20));
        assert.equal(sockets[0].readyState, 1, "收到 pong 后连接不应被误杀");

        await waitFor(() => sockets.length >= 2, 2000);
        assert.ok(states.includes("reconnecting") || states.includes("connecting"));
    } finally {
        handler.close();
    }
});

test("鉴权/协议类不可重试关闭码停止自动重连，显式 open 可恢复", async () => {
    const sockets: FakeWebSocket[] = [];
    let latestState = "";
    const handler = new ChannelWebSocketHandler("ws://test", undefined, {
        reconnectDelayMs: 10,
        reconnectJitter: 0,
        heartbeatIntervalMs: 0,
        webSocketFactory: url => {
            const socket = new FakeWebSocket(url);
            sockets.push(socket);
            return socket as unknown as WebSocket;
        },
    });
    handler.onConnectionStateChange(state => {
        latestState = state;
    });

    try {
        sockets[0].open();
        await handler.open();
        sockets[0].serverCloseWithCode(1008);
        await new Promise(resolve => setTimeout(resolve, 60));
        assert.equal(sockets.length, 1, "1008 关闭码不应触发自动重连");
        assert.equal(latestState, "closed");

        const reopen = handler.open();
        sockets[1].open();
        await reopen;
        assert.equal(latestState, "connected");
    } finally {
        handler.close();
    }
});

test("连接未稳定前不清零退避计数，稳定后才清零", async () => {
    const sockets: FakeWebSocket[] = [];
    const attempts: number[] = [];
    const handler = new ChannelWebSocketHandler("ws://test", undefined, {
        reconnectDelayMs: 15,
        reconnectJitter: 0,
        reconnectStableMs: 80,
        heartbeatIntervalMs: 0,
        webSocketFactory: url => {
            const socket = new FakeWebSocket(url);
            sockets.push(socket);
            return socket as unknown as WebSocket;
        },
    });
    handler.onConnectionStateChange((_state, attempt) => {
        attempts.push(attempt);
    });

    try {
        sockets[0].open();
        await handler.open();
        sockets[0].serverClose();
        await waitFor(() => sockets.length >= 2);
        sockets[1].open();
        await handler.open();
        sockets[1].serverClose();
        await waitFor(() => sockets.length >= 3);
        assert.ok(attempts.includes(2), `秒接秒断不应重置退避次数: ${attempts.join(",")}`);

        sockets[2].open();
        await handler.open();
        await new Promise(resolve => setTimeout(resolve, 120));
        assert.equal(attempts.at(-1), 0, "连接稳定后应清零退避次数");
    } finally {
        handler.close();
    }
});

test("自动恢复超时后暴露 canResume，手动 resumeRun 通过消息查询恢复", async () => {
    let serverAvailable = false;
    const channel = channelOf(() => streamFrames([textEvent("前段")], new Error("网络中断")));
    const api = createApi({
        state: async () => serverAvailable
            ? {status: "IDLE", stopReason: "END_TURN"}
            : {status: "RUNNING"},
        findMessages: async () => serverAvailable
            ? [
                {type: "user", text: "长任务"},
                {type: "assistant", text: "前段后段"},
            ] as MessageView[]
            : [{type: "user", text: "长任务"}] as MessageView[],
    });
    const manager = new SessionManager({
        api,
        channel,
        reconnectIntervalMs: 10,
        recoveryTimeoutMs: 50,
    });

    try {
        await manager.chat("s1", "长任务");
        assert.equal(manager.getSnapshot().canResume, true, "恢复超时应提供手动恢复检查点");
        assert.equal(manager.getSnapshot().running, false);
        assert.equal(manager.getSnapshot().reconnecting, false);

        serverAvailable = true;
        await manager.resumeRun();
        const snapshot = manager.getSnapshot();
        assert.equal(snapshot.canResume, false);
        assert.equal(snapshot.running, false);
        const assistantTexts = snapshot.messages
            .filter(m => m.role === "assistant")
            .map(m => m.text);
        assert.deepEqual(assistantTexts, ["前段后段"], "手动恢复后文本不应重复");
    } finally {
        manager.close();
    }
});

test("assistant-ui 0.16 新 API 在运行时上下文正常渲染与取 composer", async () => {
    const {createElement: h} = await import("react");
    const {renderToStaticMarkup} = await import("react-dom/server");
    const {
        AssistantRuntimeProvider,
        MessagePrimitive,
        ThreadPrimitive,
        useAui,
        useAuiState,
        useExternalStoreRuntime,
    } = await import("@assistant-ui/react");

    const PartList = () => h(
        MessagePrimitive.Root,
        null,
        h(MessagePrimitive.Parts, null, ({part}: {part: {type: string; text?: string}}) =>
            part.type === "text" && part.text ? h("span", {key: part.text}, part.text) : null),
    );

    const RowProbe = () => {
        const id = useAuiState((s: {message: {id: string}}) => s.message.id);
        return h("div", {"data-id": id}, h(PartList, null));
    };

    const ComposerProbe = () => {
        const aui = useAui();
        if (typeof aui.composer.setText !== "function") {
            throw new Error("aui.composer.setText 不可用");
        }
        return null;
    };

    const Harness = () => {
        const runtime = useExternalStoreRuntime({
            messages: [
                {id: "m1", role: "user", text: "user-msg"},
                {id: "m2", role: "assistant", text: "assistant-msg"},
            ],
            convertMessage: (m: {id: string; role: string; text: string}) => ({
                id: m.id,
                role: m.role,
                content: [{type: "text", text: m.text}],
                ...(m.role === "assistant"
                    ? {status: {type: "complete", reason: "stop"}}
                    : {}),
            }),
            onNew: async () => undefined,
            isRunning: false,
        });
        return h(
            AssistantRuntimeProvider,
            {runtime},
            h(
                ThreadPrimitive.Root,
                null,
                h(ComposerProbe, null),
                h(
                    ThreadPrimitive.Viewport,
                    null,
                    h(
                        ThreadPrimitive.Messages,
                        null,
                        ({message}: {message: {id: string}}) => h(RowProbe, {key: message.id}),
                    ),
                ),
            ),
        );
    };

    const html = renderToStaticMarkup(h(Harness));
    assert.ok(html.includes("user-msg"), html);
    assert.ok(html.includes("assistant-msg"), html);
    assert.ok(html.includes('data-id="m1"'), html);
});

test("媒体附件适配器上传状态一致，send 返回文件表 ID，remove 清理未发送文件", async () => {
    const {createMediaAttachmentAdapter} = await import("../../main/js/src/adapters/attachment-adapter");
    const removed: string[] = [];
    let failUpload = false;
    const uploaded = {
        id: "server-file-1",
        name: "cat.png",
        contentType: "image/png",
        size: 128,
        sha256: "abc",
        createdAt: "2026-01-01T00:00:00Z",
    };
    const fileApi = {
        upload: async (file: File) => {
            if (failUpload) throw new Error("网络错误");
            return uploaded;
        },
        metadata: async () => uploaded,
        remove: async (id: string) => {
            removed.push(id);
            throw new Error("模拟后端删除失败也不阻塞草稿移除");
        },
        url: (id: string) => `/v1/ai/files/${id}`,
    };
    const adapter = createMediaAttachmentAdapter(fileApi as never);
    const file = new File(["png"], "cat.png", {type: "image/png"});

    const states: any[] = [];
    for await (const item of adapter.add({file}) as AsyncIterable<any>) {
        states.push(item);
    }
    assert.equal(states.length, 2);
    assert.equal(states[0].id, states[1].id, "add 每次产出的附件 ID 必须一致");
    assert.equal(states[0].status.type, "running");
    assert.notEqual(states[1].status.type, "running");

    const sent = await adapter.send(states[1]);
    assert.equal(sent.id, "server-file-1");
    assert.equal(sent.status.type, "complete");

    const draftStates: any[] = [];
    for await (const item of adapter.add({file}) as AsyncIterable<any>) {
        draftStates.push(item);
    }
    await adapter.remove(draftStates[1]);
    assert.deepEqual(removed, ["server-file-1"]);

    failUpload = true;
    const failedStates: any[] = [];
    for await (const item of adapter.add({file}) as AsyncIterable<any>) {
        failedStates.push(item);
    }
    assert.equal(failedStates.at(-1).status.type, "incomplete");
});

test("SessionManager.chat 发送 file_ids 并保留乐观附件展示", async () => {
    const bodies: unknown[] = [];
    const channel = channelOf((_path, body) => {
        bodies.push(body);
        return streamFrames([
            textEvent("看到了"),
            {type: "llm.done", payload: {reason: "stop"}},
        ]);
    });
    const manager = new SessionManager({
        api: createApi({}),
        channel,
        reconnectIntervalMs: 5,
    });
    try {
        await manager.chat("s1", "", ["file-1"], [
            {id: "file-1", name: "a.png", contentType: "image/png", size: 100},
        ]);
        assert.equal(bodies.length, 1);
        const {client_message_id: cmid, ...restBody} = bodies[0] as Record<string, unknown>;
        assert.equal(typeof cmid, "string");
        assert.deepEqual(restBody, {text: "", file_ids: ["file-1"]});
        const user = manager.getSnapshot().messages.find(m => m.role === "user");
        assert.equal(user?.attachments?.[0]?.id, "file-1");
    } finally {
        manager.close();
    }
});

test("session-api Cloud 会话资源支持部分更新与显式 null 清除并按 snake_case 解析", async () => {
    const {createSessionApi} = await import("../../main/js/src/sdk/session-api");
    const requests: Array<{url: string; method?: string; body?: unknown}> = [];
    const fakeFetch = (async (input: unknown, init?: RequestInit) => {
        const url = String(input);
        const body = init?.body ? JSON.parse(String(init.body)) : undefined;
        requests.push({url, method: init?.method, body});
        return new Response(JSON.stringify({
            id: "s1",
            title: body?.title ?? "原标题",
            agent_id: 3,
            model_id: body && "model_id" in body ? body.model_id : 8,
            model_name: body && "model_name" in body ? body.model_name : "nvidia/nemotron-3.5-super-vl",
            reasoning_effort: "medium",
            tool_confirmations: {shell: true},
            archived: false,
            created_at: "2026-01-01T00:00:00Z",
            expires_at: null,
        }), {status: 200, headers: {"Content-Type": "application/json"}});
    }) as unknown as typeof fetch;

    const api = createSessionApi({fetch: fakeFetch});
    const partial = await api.updateSession("s1", {title: "新标题", modelId: null});
    assert.equal(partial.title, "新标题");
    assert.equal(partial.modelId, null);
    assert.deepEqual(requests[0], {
        url: "/v1/ai/sessions/s1",
        method: "PUT",
        body: {title: "新标题", model_id: null},
    });

    const fetched = await api.findSession("s1");
    assert.equal(fetched.modelId, 8);
    assert.equal(fetched.modelName, "nvidia/nemotron-3.5-super-vl");
    assert.deepEqual(fetched.toolConfirmations, {shell: true});
    assert.equal(requests[1].url, "/v1/ai/sessions/s1");
});

test("thread-list-adapter 全量走 Cloud 资源接口：分页游标、initialize 草稿配置、rename 与 generateTitle", async () => {
    const {createSessionApi} = await import("../../main/js/src/sdk/session-api");
    const {createThreadListAdapter} = await import("../../main/js/src/adapters/thread-list-adapter");
    const {AssistantMessageStream} = await import("assistant-stream");
    const calls: Array<{url: string; method: string; body?: Record<string, unknown>}> = [];
    let s1Title = "新会话";

    const baseWire = (id: string, title: string, extra: Record<string, unknown> = {}) => ({
        id, title, agent_id: 1, model_id: null, model_name: null, reasoning_effort: null,
        tool_confirmations: {}, archived: false,
        created_at: "2026-01-01T00:00:00Z", expires_at: null, ...extra,
    });
    const fakeFetch = (async (input: unknown, init?: RequestInit) => {
        const url = String(input);
        const method = init?.method ?? "GET";
        const body = init?.body ? JSON.parse(String(init.body)) as Record<string, unknown> : undefined;
        calls.push({url, method, body});
        if (url.startsWith("/v1/ai/sessions?")) {
            const items = url.includes("offset=2")
                ? [baseWire("s3", "第三页会话")]
                : [baseWire("s1", s1Title), baseWire("s2", "已命名", {archived: true})];
            return new Response(JSON.stringify({total: 51, items}),
                {status: 200, headers: {"Content-Type": "application/json"}});
        }
        if (url === "/v1/ai/sessions" && method === "POST") {
            return new Response(JSON.stringify(baseWire("created-1", body?.title as string ?? "新会话", {
                agent_id: body?.agent_id, model_id: body?.model_id,
                model_name: body?.model_name, reasoning_effort: body?.reasoning_effort,
            })), {status: 201, headers: {"Content-Type": "application/json"}});
        }
        if (url.includes("/v1/ai/sessions/") && method === "PUT") {
            const id = url.split("/").pop()!;
            if (body?.generate_title === true) {
                s1Title = "自动生成的标题";
            } else if (typeof body?.title === "string") {
                s1Title = body.title;
            }
            return new Response(JSON.stringify(baseWire(id, s1Title, {
                ...(body ?? {}),
            })), {status: 200, headers: {"Content-Type": "application/json"}});
        }
        throw new Error("未预期的请求: " + method + " " + url);
    }) as unknown as typeof fetch;

    const errors: string[] = [];
    const adapter = createThreadListAdapter({
        sessionApi: createSessionApi({fetch: fakeFetch}),
        getDraftConfig: () => ({agentId: 7, modelId: 9, modelName: "draft-model", reasoningEffort: "high"}),
        onError: e => errors.push(String(e)),
    });

    const firstPage = await adapter.list();
    assert.equal(firstPage.threads[0].title, undefined, "默认标题映射为未命名以触发框架自动标题");
    assert.equal(firstPage.threads[1].status, "archived");
    assert.equal(firstPage.nextCursor, "2");
    await adapter.list({after: firstPage.nextCursor});
    assert.ok(calls.some(c => c.url.includes("offset=2")));

    const init = await adapter.initialize("local-1");
    assert.equal(init.remoteId, "created-1");
    const createCall = calls.find(c => c.method === "POST" && c.url === "/v1/ai/sessions")!;
    assert.deepEqual(createCall.body, {
        title: "新会话", agent_id: 7, model_id: 9, model_name: "draft-model",
        reasoning_effort: "high", tool_confirmations: null,
    });

    await adapter.rename("s1", "手动改的新名字");
    const renameCall = calls.at(-1)!;
    assert.equal(renameCall.url, "/v1/ai/sessions/s1");
    assert.equal(renameCall.method, "PUT");
    assert.deepEqual(renameCall.body, {title: "手动改的新名字"});

    await adapter.archive("s1");
    assert.deepEqual(calls.at(-1)!.body, {archived: true});

    const stream = await adapter.generateTitle("s1");
    const messageStream = AssistantMessageStream.fromAssistantStream(stream);
    let generatedTitle = "";
    for await (const result of messageStream) {
        for (const part of result.parts) {
            if (part.type === "text") generatedTitle = part.text;
        }
    }
    assert.equal(generatedTitle, "自动生成的标题");
    assert.equal(errors.length, 0);
});

test("模型目录接口解析能力元数据并按需计算能力行", async () => {
    const {createConfigApi} = await import("../../main/js/src/sdk/config-api");
    let requestedUrl = "";
    const fakeFetch = (async (input: unknown) => {
        requestedUrl = String(input);
        return new Response(JSON.stringify([
            {
                config_id: 1,
                provider_name: "Magpie",
                base_url: "http://magpie.local",
                default_model: "nvidia/super-vl",
                error: null,
                models: [
                    {
                        id: "nvidia/super-vl",
                        name: "Nemotron 3.5 Super VL",
                        owned_by: "nvidia",
                        context_window: 1048576,
                        input_modalities: ["text", "image"],
                        reasoning: true,
                        reasoning_efforts: ["none", "low", "high", "max"],
                        tool_call: true,
                        has_capability_metadata: true,
                    },
                    {
                        id: "plain-model",
                        name: "plain-model",
                        has_capability_metadata: false,
                    },
                ],
            },
        ]), {status: 200, headers: {"Content-Type": "application/json"}});
    }) as unknown as typeof fetch;

    const api = createConfigApi({fetch: fakeFetch});
    const groups = await api.fetchModelCatalog(true);
    assert.ok(requestedUrl.endsWith("/v1/ai/model-configs/catalog?refresh=true"));
    assert.equal(groups.length, 1);
    assert.equal(groups[0].configId, 1);
    assert.equal(groups[0].providerName, "Magpie");
    const rich = groups[0].models[0];
    assert.equal(rich.contextWindow, 1048576);
    assert.equal(rich.hasCapabilityMetadata, true);

    const utils = await import("../../main/js/src/app/modelPickerUtils");
    assert.deepEqual(utils.modelEffortLevels(rich), ["none", "low", "high", "max"]);
    assert.deepEqual(utils.modelEffortLevels(groups[0].models[1]), ["low", "medium", "high"]);
    assert.deepEqual(
        utils.modelCapabilityFlags(rich).map(flag => `${flag.label}:${flag.supported}`),
        ["图像:true", "PDF:false", "音频:false", "视频:false", "推理:true", "工具:true"],
    );
    const plain = groups[0].models[1];
    assert.equal(plain.hasCapabilityMetadata, false);
    assert.deepEqual(utils.modelCapabilityFlags(plain), []);
    assert.equal(utils.formatContextWindow(1048576), "1,048,576");
    assert.equal(utils.effortShortCn("xhigh"), "极高");
    assert.deepEqual(utils.splitModelLabel("Kimi K3.2 Flash · WorkBuddy"), {main: "Kimi K3.2 Flash", suffix: "WorkBuddy"});
});

test("主题预设与 index.html 防闪烁脚本白名单一致，ThemeSwitcher 可正常渲染", async () => {
    const {readFileSync} = await import("node:fs");
    const palettesModule = await import("../../main/js/src/app/theme/palettes");
    const html = readFileSync("src/main/js/index.html", "utf8");
    for (const item of palettesModule.PALETTES) {
        assert.ok(html.includes(`"${item.id}"`), `index.html 内联脚本应包含配色 ${item.id}`);
        assert.ok(item.swatches.every(color => /^#[0-9a-f]{6}$/i.test(color)));
    }
    assert.ok(html.includes(palettesModule.PALETTE_STORAGE_KEY));
    assert.ok(html.includes(palettesModule.MODE_STORAGE_KEY));

    const {createElement: h} = await import("react");
    const {renderToStaticMarkup} = await import("react-dom/server");
    const {AppThemeProvider} = await import("../../main/js/src/app/theme/ThemeProvider");
    const ThemeSwitcher = (await import("../../main/js/src/app/ThemeSwitcher")).default;
    const htmlOut = renderToStaticMarkup(h(AppThemeProvider, null, h(ThemeSwitcher, null)));
    assert.ok(htmlOut.includes('aria-label="切换主题"'), htmlOut);
});

test("文字头像首字符与确定性色板索引", async () => {
    const {avatarInitial, avatarToneIndex, AVATAR_TONE_COUNT, isImageAvatar} =
        await import("../../main/js/src/app/avatarUtils");
    assert.equal(avatarInitial("默认助手"), "默");
    assert.equal(avatarInitial("kimi workbuddy"), "K");
    assert.equal(avatarInitial("🤖 助手"), "🤖");
    assert.equal(avatarInitial(""), "A");
    assert.equal(avatarInitial(undefined), "A");
    const t1 = avatarToneIndex("默认助手");
    assert.equal(t1, avatarToneIndex("默认助手"));
    assert.ok(t1 >= 0 && t1 < AVATAR_TONE_COUNT);
    assert.ok(avatarToneIndex("Kimi") >= 0 && avatarToneIndex("Kimi") < AVATAR_TONE_COUNT);
    assert.ok(isImageAvatar("/v1/ai/files/abc"));
    assert.ok(isImageAvatar("https://example.com/a.png"));
    assert.ok(!isImageAvatar("🤖"));
});

test("回复底部元数据按模型与耗时拼接，流式与历史耗时一致", async () => {
    const {formatDurationZh, buildAssistantFooterMeta} =
        await import("../../main/js/src/app/assistantMeta");
    assert.equal(formatDurationZh(239000), "3 分钟 59 秒");
    assert.equal(formatDurationZh(45000), "45 秒");
    assert.equal(formatDurationZh(3665000), "1 小时 1 分钟");
    assert.equal(formatDurationZh(undefined), null);
    assert.equal(
        buildAssistantFooterMeta("Kimi K3.2 Flash · WorkBuddy", 239000),
        "Kimi K3.2 Flash · WorkBuddy · 3 分钟 59 秒",
    );

    const {mergeHistory} = await import("../../main/js/src/sdk/history");
    const {completeMessage} = await import("../../main/js/src/sdk/messages");
    const history = mergeHistory([
        {id: "u1", type: "user", text: "你好", createdAt: "2026-01-01T00:00:00.000Z"},
        {id: "a1", type: "assistant", text: "", createdAt: "2026-01-01T00:00:05.000Z",
            parts: [{type: "tool_call", id: "t1", name: "search", arguments: "{}"}]},
        {id: "t1r", type: "tool", text: "", createdAt: "2026-01-01T00:00:10.000Z"},
        {id: "u2usage", type: "usage", text: "", createdAt: "2026-01-01T00:00:20.000Z"},
        {id: "a2", type: "assistant", text: "结果", createdAt: "2026-01-01T00:03:59.000Z"},
    ], () => new Date("2026-01-01T00:10:00Z"));
    assert.equal(history.length, 2);
    const assistant = history[1];
    assert.equal(assistant.durationMs, 239000);
    assert.equal(buildAssistantFooterMeta("Kimi", assistant.durationMs), "Kimi · 3 分钟 59 秒");

    const liveDone = completeMessage([{
        id: "la", role: "assistant", text: "ok", reasoning: "", tools: [], parts: [{type: "text", text: "ok"}],
        status: "running", createdAt: new Date(1000),
    }], "la", "stop", undefined, new Date(240000));
    assert.equal(liveDone[0].durationMs, 239000);
});

test("附件内联 mention formatter 与粘贴文件名分配可稳定往返", async () => {
    const {attachmentFormatter, allocatePastedLabel, isInlineAttachmentLabel, displayAttachmentMention} =
        await import("../../main/js/src/app/attachmentMentions");
    const item = {id: "pasted-image-1.png", type: "attachment", label: "pasted-image-1.png"};
    assert.equal(attachmentFormatter.serialize(item), "@pasted-image-1.png");
    const text = "bug 粘贴图片 另外 @pasted-image-1.png 看看";
    const parsed = attachmentFormatter.parse(text);
    assert.deepEqual(parsed, [
        {kind: "text", text: "bug 粘贴图片 另外 "},
        {kind: "mention", type: "attachment", id: "pasted-image-1.png", label: "pasted-image-1.png"},
        {kind: "text", text: " 看看"},
    ]);
    const rebuilt = parsed.map(part => part.kind === "text" ? part.text : attachmentFormatter.serialize(part)).join("");
    assert.equal(rebuilt, text);

    const used = new Set<string>(["pasted-image-1.png"]);
    const png = new File(["abc"], "image.png", {type: "image/png"});
    const a1 = allocatePastedLabel(png, 1, used);
    assert.equal(a1.label, "pasted-image-2.png");
    const a2 = allocatePastedLabel(png, 1, used);
    assert.equal(a2.label, "pasted-image-3.png");
    assert.ok(isInlineAttachmentLabel(a1.label));
    assert.ok(!isInlineAttachmentLabel("photo.png"));
    assert.equal(displayAttachmentMention("pasted-image-2.png"), "@pasted-image-2.png");
});

test("过程时间线工具行提取、命令计数与标题文案", async () => {
    const {toolLineOf, traceHeaderLabel, traceToolStats} =
        await import("../../main/js/src/app/traceUtils");
    assert.equal(
        toolLineOf("shell", JSON.stringify({command: "cd /app && grep -n resume"})).line,
        "Shell cd /app && grep -n resume",
    );
    assert.equal(
        toolLineOf("read", JSON.stringify({path: "src/sdk/session-manager.ts", offset: 20, limit: 40})).line,
        "读取 session-manager.ts offset=20 limit=40",
    );
    assert.equal(
        toolLineOf("shell", JSON.stringify({command: "ls\n-la"})).line,
        "Shell ls -la",
    );
    assert.equal(traceHeaderLabel(7, true), "已运行 7 条命令");
    assert.equal(traceHeaderLabel(2, false), "已运行 2 个操作");
    assert.equal(traceHeaderLabel(0, false), "处理过程");
    const content = [
        {type: "reasoning"},
        {type: "tool-call", toolName: "shell"},
        {type: "tool-call", toolName: "shell"},
        {type: "text"},
    ];
    assert.deepEqual(traceToolStats(content, [0, 1, 2]), {toolCount: 2, shellOnly: true});
    assert.deepEqual(traceToolStats(content, [1, 2]), {toolCount: 2, shellOnly: true});
});


test("工具之间的叙述文本归入轨迹组，最终回答留在轨迹外", async () => {
    const {createTraceGroupBy} = await import("../../main/js/src/app/traceUtils");
    const items = [
        {type: "reasoning", text: "先看一下"},
        {type: "tool-call", toolName: "shell", argsText: "{}"},
        {type: "text", text: "中间查到的结果，再确认一下"},
        {type: "tool-call", toolName: "shell", argsText: "{}"},
        {type: "text", text: "这是最终回答"},
    ];
    const groupBy = createTraceGroupBy(items as never);
    const paths = (items as never[]).map(p => groupBy(p));
    assert.deepEqual(paths, [
        ["group-trace"],
        ["group-trace"],
        ["group-trace"],
        ["group-trace"],
        [],
    ]);

    const plainText = [{type: "text", text: "普通回答"}];
    const plainGroupBy = createTraceGroupBy(plainText as never);
    assert.deepEqual((plainText as never[]).map(p => plainGroupBy(p))[0], []);
});

test("媒体预览类型识别、内部文件 URL 与下载地址生成不直接跳转链接", async () => {
    const {mediaKindOf, isPreviewableMediaUrl, fileIdFromUrl, downloadUrlOf} =
        await import("../../main/js/src/app/media/mediaTypes");
    assert.equal(mediaKindOf("video/mp4"), "video");
    assert.equal(mediaKindOf("audio/ogg"), "audio");
    assert.equal(mediaKindOf(null, "https://a.example.com/pic.PNG?x=1"), "image");
    assert.equal(mediaKindOf(null, "report.pdf#p=1"), "pdf");
    assert.equal(mediaKindOf(null, "a.mp3"), "audio");
    assert.equal(isPreviewableMediaUrl("/v1/ai/files/2fdaa819-a389-4ac8-bded-814bbda0b025"), true);
    assert.equal(isPreviewableMediaUrl("https://example.com/article"), false);
    assert.equal(isPreviewableMediaUrl("#anchor"), false);
    assert.equal(fileIdFromUrl("http://localhost/v1/ai/files/f-123?download=true"), "f-123");
    assert.equal(downloadUrlOf("/v1/ai/files/f-123"), "/v1/ai/files/f-123?download=true");
});

test("工具媒体标签解析提取 file_id 与预览地址并清理原文", async () => {
    const {extractToolMedia} = await import("../../main/js/src/app/toolViews/mediaResult");
    const raw = '<media file_id="id-1" name="a&amp;b.png" content_type="image/png" url="/v1/ai/files/id-1"/>\n已读取图片';
    const parsed = extractToolMedia(raw);
    assert.equal(parsed.media.length, 1);
    assert.equal(parsed.media[0].fileId, "id-1");
    assert.equal(parsed.media[0].name, "a&b.png");
    assert.equal(parsed.media[0].contentType, "image/png");
    assert.equal(parsed.cleanText, "已读取图片");
});

test("音频 WAV 编码与非原生音频/视频识别为模型预处理提供纯函数保障", async () => {
    const {encodeMonoWavPcm16, resampleToMono, needsAudioTranscode, isNativeModelAudio, isVideoMedia} =
        await import("../../main/js/src/adapters/media-prepare");
    const avg = resampleToMono([new Float32Array([1, 3]), new Float32Array([3, 1])], 16000, 16000);
    assert.deepEqual(Array.from(avg), [2, 2]);
    const mono = resampleToMono([new Float32Array([0, 2, 4, 6])], 4, 2);
    assert.deepEqual(Array.from(mono), [0, 4]);

    const wav = encodeMonoWavPcm16(new Float32Array([0, 1, -1]), 16000);
    assert.equal(wav.byteLength, 44 + 6);
    const view = new DataView(wav);
    assert.equal(String.fromCharCode(view.getUint8(0), view.getUint8(1), view.getUint8(2), view.getUint8(3)), "RIFF");
    assert.equal(view.getUint16(22, true), 1);
    assert.equal(view.getUint32(24, true), 16000);
    assert.equal(view.getUint16(34, true), 16);

    assert.equal(needsAudioTranscode("audio/ogg"), true);
    assert.equal(needsAudioTranscode("audio/mp4"), true);
    assert.equal(needsAudioTranscode("audio/x-wav"), false);
    assert.equal(isNativeModelAudio("audio/mpeg"), true);
    assert.equal(isVideoMedia("video/mp4"), true);
    assert.equal(isVideoMedia("audio/mp4"), false);
});

test("收件箱 InboxItem 与流式 inbox.steered 事件解析为驼峰结构", async () => {
    const {parseInboxItem, parseInboxList, parseStreamEvent} =
        await import("../../main/js/src/sdk/protocol");
    const item = parseInboxItem({
        id: "q1", text: "排队2", delivery: "steer",
        file_ids: ["f1"], model_file_ids: ["m1"], created_at: "2026-12-25T10:00:00Z",
        attachments: [{id: "f1", name: "a.png", content_type: "image/png", size: 120}],
    });
    assert.equal(item?.delivery, "steer");
    assert.equal(item?.attachments?.[0]?.contentType, "image/png");
    assert.deepEqual(item?.modelFileIds, ["m1"]);
    assert.equal(parseInboxList([null, {text: "no-id"}, item]).length, 1);

    const ev = parseStreamEvent({type: "inbox.steered", payload: {item: {
        id: "s2", text: "引导", delivery: "steer", attachments: [],
    }}});
    assert.equal(ev?.type, "inbox.steered");
    assert.equal(parseStreamEvent({type: "inbox.changed", payload: {count: 1}})?.type, "inbox.changed");
});

test("SessionManager 收件箱操作与快照 inbox 同步（含 undo 取回条目）", async () => {
    const {SessionManager} = await import("../../main/js/src/sdk/session-manager");
    let current: MessageView[] = [
        {id: "i1", type: "user", text: "排1", status: "queued", deliveryStatus: "queue"},
        {id: "i2", type: "user", text: "排2", status: "queued", deliveryStatus: "queue"},
    ];
    const actions: unknown[] = [];
    const api = {
        findMessages: async () => [...current],
        state: async () => ({status: "IDLE", stopReason: null, pendingApproval: null}),
        removeMessage: async (_sid: string, messageId: string) => {
            actions.push({messageId, op: "remove"});
            current = current.filter(item => item.id !== messageId);
            return [...current];
        },
        updateMessageStatus: async () => [...current],
        reorderMessages: async () => [...current],
    };
    const channel = {
        open: async () => undefined,
        close: () => undefined,
        onConnectionChange: () => () => undefined,
        request: async () => undefined,
        async *stream(_method: string, _path: string, body: unknown) {
            const text = (body as {text: string}).text;
            current = [...current, {id: "i3", type: "user", text, status: "queued", deliveryStatus: "queue"}];
            yield {responseId: "r1", path: "/p", headers: {is_final: false, status_code: 206}, body: {type: "message.queued", payload: {}}};
            yield {responseId: "r1", path: "/p", headers: {is_final: true, status_code: 200}, body: null};
        },
    };
    const manager = new SessionManager({api: api as never, channel: channel as never, reconnectIntervalMs: 5});
    try {
        await manager.loadSession("s1");
        assert.equal(manager.getSnapshot().inbox.length, 2);
        assert.equal(manager.getSnapshot().messages.length, 0, "queued 消息不重复进聊天正文");

        await manager.queueOrSteer("s1", "排3", [], undefined, "queue");
        assert.equal(manager.getSnapshot().inbox.length, 3);

        const undone = await manager.inboxAction("i1", "undo");
        assert.equal(undone?.text, "排1");
        assert.equal(manager.getSnapshot().inbox.some(i => i.id === "i1"), false);
        assert.deepEqual(actions[0], {messageId: "i1", op: "remove"});
    } finally {
        manager.close();
    }
});

test("cancel 失败时不伪造已取消状态并从消息状态对账恢复", async () => {
    const channel = channelOf(() => streamFrames([]));
    const api = createApi({
        updateSession: async (_id: string, patch: {cancel?: boolean}) => {
            if (patch.cancel) {
                throw new ChannelResponseError(409, "当前会话正在等待审批", "APPROVAL_PENDING");
            }
            return {id: "s1", title: "问题", agentId: null, createdAt: "", expiresAt: null};
        },
        state: async () => ({status: "IDLE", stopReason: "END_TURN"}),
        findMessages: async () => [
            {id: "u1", type: "user", text: "问题"},
            {id: "a1", type: "assistant", text: "服务端回复"},
        ] as MessageView[],
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5});
    try {
        await manager.loadSession("s1");
        await manager.cancel();
        assert.equal(manager.getSnapshot().running, false);
        assert.deepEqual(manager.getSnapshot().messages.map(m => m.text), ["问题", "服务端回复"]);
    } finally {
        manager.close();
    }
});

test("branch 等待接口返回期间切换会话不会强制跳回旧会话", async () => {
    let release!: () => void;
    const gate = new Promise<void>(resolve => {
        release = resolve;
    });
    let loadedSessions = 0;
    const api = createApi({
        findMessages: async (id: string) => id === "s1"
            ? [{id: "u1", type: "user", text: "第一问"}] as MessageView[]
            : [{id: "u2", type: "user", text: "另一会话"}] as MessageView[],
        createSession: async () => {
            await gate;
            return {id: "b1", title: "分支", agentId: null, createdAt: "", expiresAt: null};
        },
    });
    const manager = new SessionManager({api, channel: channelOf(() => streamFrames([])), reconnectIntervalMs: 5});
    try {
        await manager.loadSession("s1");
        const branching = manager.branchFromMessage("u1");
        await new Promise(resolve => setTimeout(resolve, 10));
        await manager.loadSession("s2");
        release();
        await branching;
        assert.equal(manager.getSnapshot().sessionId, "s2");
        assert.deepEqual(manager.getSnapshot().messages.map(m => m.text), ["另一会话"]);
        loadedSessions++;
        assert.equal(loadedSessions, 1);
    } finally {
        release();
        manager.close();
    }
});

test("4xx 业务拒绝清理未落库乐观 user，网络未确认恢复按服务端历史对账", async () => {
    const api = createApi({
        state: async () => ({status: "IDLE"}),
        findMessages: async () => [{id: "u0", type: "user", text: "已落库"}] as MessageView[],
        createSession: async (input) => {
            branchIndexes.push(input?.userMessageIndex ?? -1);
            return {id: "b1", title: "分支", agentId: null, createdAt: "", expiresAt: null};
        },
    });
    const branchIndexes: number[] = [];
    const rejectedChannel = channelOf(path => path.endsWith("/messages")
        ? streamFrames([{type: "llm.tool_result", payload: {}}], undefined)
        : streamFrames([]));
    const failingChannel: Channel = {
        ...rejectedChannel,
        stream: (method, path, body) => path.endsWith("/messages")
            ? (async function* () {
                yield {
                    responseId: "r1", path, headers: {status_code: 409, is_final: true},
                    body: {error_code: "AGENT_BUSY", error_message: "忙"},
                };
            })()
            : streamFrames([]),
    };
    const m1 = new SessionManager({api, channel: failingChannel, reconnectIntervalMs: 5});
    try {
        await m1.loadSession("s1");
        await m1.chat("s1", "失败消息");
        assert.equal(m1.getSnapshot().messages.filter(m => m.role === "user").length, 1);
        await m1.branchFromMessage("u0");
        assert.deepEqual(branchIndexes, [0]);
    } finally {
        m1.close();
    }

    const offlineChannel = channelOf(() => streamFrames([], new Error("WS closed")));
    const m2 = new SessionManager({api, channel: offlineChannel, reconnectIntervalMs: 5, recoveryTimeoutMs: 50});
    try {
        await m2.loadSession("s1");
        await m2.chat("s1", "未送达");
        assert.deepEqual(m2.getSnapshot().messages.map(m => m.text), ["已落库"]);
    } finally {
        m2.close();
    }
});

test("恢复时消息查询返回非 409 的 4xx 立即失败而不重试 60 秒", async () => {
    let stateCalls = 0;
    const channel = channelOf(() => streamFrames([textEvent("半截")], new Error("连接断开")));
    const api = createApi({
        state: async () => {
            stateCalls++;
            throw new ChannelResponseError(404, "会话不存在", "SESSION_NOT_FOUND");
        },
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5, recoveryTimeoutMs: 60000});
    const started = Date.now();
    try {
        await manager.chat("s1", "问题");
        assert.ok(Date.now() - started < 2000);
        assert.equal(stateCalls, 1);
        assert.equal(manager.getSnapshot().running, false);
        assert.ok(manager.getSnapshot().messages.some(m => m.role === "error" && m.text === "会话不存在"));
    } finally {
        manager.close();
    }
});

test("运行中重入 chat 自动按排队处理且不打断首轮流", async () => {
    let release!: () => void;
    const gate = new Promise<void>(resolve => {
        release = resolve;
    });
    let firstSent = false;
    let messageCalls = 0;
    const channel = channelOf((_path, _body) => (async function* () {
        messageCalls++;
        const currentCall = messageCalls;
        if (currentCall > 1) {
            yield {
                responseId: "q1", path: "/messages",
                headers: {status_code: 206, is_final: false},
                body: {type: "message.queued", payload: {}},
            };
            yield {
                responseId: "q1", path: "/messages",
                headers: {status_code: 200, is_final: true}, body: null,
            };
            return;
        }
        yield {
            responseId: "r1", path: "/messages",
            headers: {status_code: 206, is_final: false},
            body: textEvent("第一"),
        };
        firstSent = true;
        await gate;
        yield {
            responseId: "r1", path: "/messages", headers: {status_code: 206, is_final: false},
            body: {type: "llm.done", payload: {reason: "stop"}},
        };
        yield {
            responseId: "r1", path: "/messages", headers: {status_code: 200, is_final: true}, body: null,
        };
    })());
    const api = createApi({
        findMessages: async () => [
            {id: "q2", type: "user", text: "第二条", status: "queued", deliveryStatus: "queue"},
        ] as MessageView[],
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5});
    try {
        const first = manager.chat("s1", "首条");
        await waitFor(() => firstSent);
        await manager.chat("s1", "第二条");
        assert.equal(manager.getSnapshot().inbox.length, 1);
        assert.equal(manager.getSnapshot().inbox[0].text, "第二条");
        assert.equal(manager.getSnapshot().running, true);
        release();
        await first;
        assert.equal(manager.getSnapshot().running, false);
        assert.equal(manager.getSnapshot().messages.find(m => m.role === "assistant")?.text, "第一");
    } finally {
        release();
        manager.close();
    }
});

test("发送接口返回 message.queued 时清理乐观占位并从 messages status 同步队列", async () => {
    const channel = channelOf(() => streamFrames([
        {type: "message.queued", payload: {status: "queued"}},
    ]));
    const api = createApi({
        state: async () => ({status: "RUNNING"}),
        findMessages: async () => [
            {id: "q9", type: "user", text: "自动排队", status: "queued", deliveryStatus: "queue"},
        ] as MessageView[],
    });
    const manager = new SessionManager({api, channel, reconnectIntervalMs: 5, pollIntervalMs: 50});
    try {
        await manager.chat("s1", "自动排队");
        const snapshot = manager.getSnapshot();
        assert.equal(snapshot.inbox.length, 1);
        assert.equal(snapshot.inbox[0].text, "自动排队");
        assert.equal(snapshot.messages.filter(m => m.role === "assistant").length, 0, "不残留空的乐观 assistant 占位");
        assert.equal(snapshot.running, true);
    } finally {
        manager.close();
    }
});

test("纯函数合并：重复 tool_call 原位保留结果、同名无 id 工具按序匹配、usage 不跨 user 归属", async () => {
    const {mergeHistory} = await import("../../main/js/src/sdk/history");
    const {addToolCall} = await import("../../main/js/src/sdk/messages");
    const baseMessage = {
        id: "a1", role: "assistant" as const, text: "", reasoning: "",
        tools: [
            {id: "t1", name: "shell", arguments: "1", result: "r0"},
            {id: "t2", name: "write", arguments: "2"},
        ],
        parts: [{type: "tool" as const, toolId: "t1"}, {type: "tool" as const, toolId: "t2"}],
        status: "running" as const, createdAt: new Date(),
    };
    const updated = addToolCall([baseMessage], "a1", {id: "t1", name: "shell", arguments: "1-upd"});
    assert.deepEqual(updated[0].tools.map(t => t.id), ["t1", "t2"]);
    assert.equal(updated[0].tools[0].result, "r0");
    assert.equal(updated[0].tools[0].arguments, "1-upd");

    const merged = mergeHistory([
        {id: "u1", type: "user", text: "q1"},
        {
            id: "a1", type: "assistant",
            parts: [
                {type: "tool_call", id: "", name: "shell", arguments: "{}"},
                {type: "tool_call", id: "", name: "shell", arguments: "{}"},
            ],
        },
        {
            id: "tr1", type: "tool",
            toolResults: [
                {name: "shell", result: "r1", isError: false},
                {name: "shell", result: "r2", isError: false},
            ],
        },
        {id: "u2", type: "user", text: "q2"},
        {id: "us1", type: "usage", usage: {promptTokens: 9, completionTokens: 9, totalTokens: 18}},
    ] as MessageView[], () => new Date("2026-01-01T00:00:00Z"));
    const assistant = merged.find(m => m.role === "assistant")!;
    assert.equal(assistant.tools[0].result, "r1");
    assert.equal(assistant.tools[1].result, "r2");
    assert.equal(assistant.usage, undefined);
});

test("附件元数据读取与 modelFileIds-only 空消息校验与后端一致", async () => {
    const {readAttachmentModelMeta} = await import("../../main/js/src/adapters/attachment-adapter");
    assert.deepEqual(readAttachmentModelMeta({size: 12}, "f1"), {size: 12, modelFileIds: ["f1"]});
    assert.deepEqual(readAttachmentModelMeta({size: 3, modelFileIds: ["d1", "d2"]}, "f1"),
        {size: 3, modelFileIds: ["d1", "d2"]});
    assert.deepEqual(readAttachmentModelMeta(undefined, "f2"), {size: 0, modelFileIds: ["f2"]});

    let sentBody: unknown;
    const channel: Channel = {
        open: async () => undefined,
        request: async () => ({}),
        stream: (_method, path, body) => {
            sentBody = body;
            return streamFrames([{type: "llm.done", payload: {reason: "stop"}}]);
        },
        close: () => undefined,
    };
    const manager = new SessionManager({api: createApi({}), channel});
    try {
        await manager.chat("s1", "", [], [], ["derived-1"]);
        const {client_message_id: cmid, ...restBody} = sentBody as Record<string, unknown>;
        assert.equal(typeof cmid, "string");
        assert.deepEqual(restBody, {text: "", model_file_ids: ["derived-1"]});
    } finally {
        manager.close();
    }
});

test("附件上传/预处理未完成时处于 running 状态并禁止发送判断", async () => {
    const {createMediaAttachmentAdapter, hasUploadingAttachment} =
        await import("../../main/js/src/adapters/attachment-adapter");
    let releaseUpload!: (value: unknown) => void;
    const uploadGate = new Promise(resolve => { releaseUpload = resolve; });
    const fakeApi = {
        upload: () => uploadGate,
        metadata: async () => { throw new Error("unused"); },
        remove: async () => undefined,
        url: (id: string) => id,
    };
    const adapter = createMediaAttachmentAdapter(fakeApi as never);
    const gen = adapter.add({file: new File(["png"], "pic.png", {type: "image/png"})} as never);

    const first = await gen.next();
    assert.equal(first.done, false);
    const uploadingList = [first.value];
    assert.equal(uploadingList[0].status.type, "running");
    assert.equal(hasUploadingAttachment(uploadingList), true);

    releaseUpload({id: "server-file-1", name: "pic.png", contentType: "image/png", size: 3, sha256: "x", createdAt: ""});
    const second = await gen.next();
    assert.equal(second.done, false);
    assert.equal(second.value!.status.type, "requires-action");
    assert.equal(hasUploadingAttachment([second.value!]), false);
    await gen.next();
});
