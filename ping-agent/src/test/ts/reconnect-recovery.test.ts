import assert from "node:assert/strict";
import {test} from "node:test";
import {ChannelResponseError, type Channel, type ChannelConnectionState, type ChannelResponse} from "../../main/js/src/sdk/channel";
import type {SessionApi} from "../../main/js/src/sdk/session-api";
import {SessionManager} from "../../main/js/src/sdk/session-manager";
import type {CommandBody, HistoryPageWire, RuntimeSessionSnapshot, SubmissionAckWire, WireTimelineEvent} from "../../main/js/src/sdk/types";

class StreamController {
    path = "";
    returned = false;
    private queue: ChannelResponse[] = [];
    private waiter: (() => void) | null = null;
    private done = false;
    private error: Error | null = null;

    push(body: unknown) {
        this.queue.push({
            responseId: `r-${Math.random()}`,
            path: this.path,
            headers: {status_code: 206, is_final: false},
            body,
        });
        this.notify();
    }

    end() {
        this.done = true;
        this.notify();
    }

    fail(error: Error) {
        this.error = error;
        this.notify();
    }

    iterable(): AsyncIterable<ChannelResponse> {
        const self = this;
        return {
            [Symbol.asyncIterator]() {
                return {
                    async next(): Promise<IteratorResult<ChannelResponse>> {
                        while (self.queue.length === 0 && !self.done && !self.error) {
                            await new Promise<void>(resolve => {
                                self.waiter = resolve;
                            });
                        }
                        if (self.error) throw self.error;
                        const value = self.queue.shift();
                        if (value) return {value, done: false};
                        return {value: undefined as unknown as ChannelResponse, done: true};
                    },
                    async return(): Promise<IteratorResult<ChannelResponse>> {
                        self.returned = true;
                        self.done = true;
                        self.notify();
                        return {value: undefined as unknown as ChannelResponse, done: true};
                    },
                };
            },
        };
    }

    private notify() {
        const wake = this.waiter;
        this.waiter = null;
        wake?.();
    }
}

class FakeChannel implements Channel {
    openCalls = 0;
    openError: Error | null = null;
    readonly streamPaths: string[] = [];
    readonly controllers: StreamController[] = [];
    private connectionListener: ((state: ChannelConnectionState, attempt: number) => void) | null = null;

    async open(): Promise<void> {
        this.openCalls++;
        if (this.openError) throw this.openError;
    }

    async request(): Promise<unknown> {
        return undefined;
    }

    stream(_method: string, path: string): AsyncIterable<ChannelResponse> {
        const controller = new StreamController();
        controller.path = path;
        this.streamPaths.push(path);
        this.controllers.push(controller);
        return controller.iterable();
    }

    onConnectionChange(listener: (state: ChannelConnectionState, attempt: number) => void): () => void {
        this.connectionListener = listener;
        return () => {
            this.connectionListener = null;
        };
    }

    emitConnection(state: ChannelConnectionState, attempt: number) {
        this.connectionListener?.(state, attempt);
    }

    close(): void {
    }
}

type FakeApiOptions = {
    snapshot?: RuntimeSessionSnapshot;
    historyPages?: HistoryPageWire[];
};

function makeSnapshot(overrides: Partial<RuntimeSessionSnapshot["state"]> = {}): RuntimeSessionSnapshot {
    return {
        session_id: "s1",
        metadata: {title: "会话", archived: false, created_at: "2026-01-01T00:00:00Z", expires_at: null},
        config: {agent_id: 3, model_id: 4, model_name: "m", reasoning_effort: "high", workspace_id: "w", tool_confirmations: {}},
        state: {type: "IDLE", queue_paused: false, queue: {items: []}, pending_approval: null, ...overrides},
    };
}

function event(type: string, cursor: string | null, body: Record<string, unknown>, id = `ev-${cursor ?? Math.random()}`): WireTimelineEvent {
    return {type, id, cursor, timestamp: "2026-01-01T00:00:01Z", body};
}

function fakeApi(options: FakeApiOptions = {}) {
    const submitted: CommandBody[] = [];
    const createdSpecs: Array<Record<string, unknown>> = [];
    const api: SessionApi = {
        findSessions: async () => ({total: 0, items: []}),
        findSession: async id => ({
            id, title: "会话", agentId: 3, createdAt: "", expiresAt: null,
        }),
        createSession: async input => {
            createdSpecs.push(input as Record<string, unknown>);
            return {id: "branch-1", title: "分支", agentId: 3, createdAt: "", expiresAt: null};
        },
        updateSession: async () => ({
            id: "s1", title: "会话", agentId: null, createdAt: "", expiresAt: null,
        }),
        snapshot: async () => options.snapshot ?? makeSnapshot(),
        deleteSession: async () => undefined,
        history: async (_id, _cursor, _limit, _direction) =>
            options.historyPages?.shift() ?? {items: [], first_cursor: null, last_cursor: null, has_more: false},
        submit: async (_id, command): Promise<SubmissionAckWire> => {
            submitted.push(command);
            return {type: "STARTED", command_id: "c", turn_id: "turn-1"};
        },
    };
    return {api, submitted, createdSpecs};
}

async function waitFor(condition: () => boolean, timeoutMs = 2000): Promise<void> {
    const deadline = Date.now() + timeoutMs;
    while (!condition()) {
        if (Date.now() > deadline) throw new Error("等待条件超时");
        await new Promise(resolve => setTimeout(resolve, 5));
    }
}

test("loadSession 用 SessionSnapshot 与 TimelineEvent 历史投影消息、审批与队列", async () => {
    const channel = new FakeChannel();
    const {api} = fakeApi({
        snapshot: makeSnapshot({
            type: "PARKED",
            queue: {items: [{item_id: "q1", text: "排队的", delivery: "QUEUE"}]},
            pending_approval: {
                question_id: "q-ev",
                calls: [{key: "k1", name: "sh", arguments: "{}", awaiting_decision: true}],
            },
        }),
        historyPages: [{
            items: [
                event("message.user", "1", {message_id: "m1", text: "查一下"}),
                event("message.assistant", "2", {message_id: "m2", text: "", reasoning: "", tool_calls: [{id: "t1", name: "sh", arguments: "{}"}]}),
                event("message.tool", "3", {tool_results: [{id: "t1", name: "sh", result: "ok", is_error: false}]}),
            ],
            first_cursor: "1", last_cursor: "3", has_more: false,
        }],
    });
    const sdk = new SessionManager({api, channel, reconnectIntervalMs: 50});
    await sdk.loadSession("s1");

    const snap = sdk.getSnapshot();
    assert.equal(snap.loading, false);
    assert.equal(snap.messages.length, 2);
    assert.equal(snap.messages[0].text, "查一下");
    assert.equal(snap.messages[1].tools[0].result, "ok");
    assert.equal(snap.inbox.length, 1);
    assert.equal(snap.inbox[0].id, "q1");
    assert.equal(snap.pendingApproval?.questionId, "q-ev");
    assert.ok(channel.streamPaths[0].includes("/v1/ai/sessions/s1/stream?cursor=3"));
    sdk.close();
});

test("实时 TimelineEvent 流叠加 token delta 并用落盘消息替换临时气泡，队列与终态同步", async () => {
    const channel = new FakeChannel();
    const {api} = fakeApi({historyPages: [{items: [], has_more: false, last_cursor: "5", first_cursor: null}]});
    const sdk = new SessionManager({api, channel, reconnectIntervalMs: 50});
    await sdk.loadSession("s1");
    await waitFor(() => channel.controllers.length === 1);
    const stream = channel.controllers[0];

    stream.push(event("llm.text.delta", null, {text: "你"}, "turn-a"));
    stream.push(event("llm.text.delta", null, {text: "好"}, "turn-a"));
    await waitFor(() => sdk.getSnapshot().messages.length === 1);
    assert.equal(sdk.getSnapshot().messages[0].text, "你好");
    assert.equal(sdk.getSnapshot().messages[0].status, "running");

    stream.push(event("message.assistant", "6", {message_id: "m-a", text: "你好", tool_calls: []}, "m-a"));
    stream.push(event("queue.changed", "7", {items: [{item_id: "i2", text: "后续", delivery: "STEER"}], paused: false}, "q-ev"));
    stream.push(event("session.status", "8", {status: "IDLE", run_id: "turn-a", stop_reason: "END_TURN"}, "s-end"));
    await waitFor(() => sdk.getSnapshot().messages.some(m => m.id === "m-a"));

    const snap = sdk.getSnapshot();
    assert.equal(snap.messages.filter(m => m.role === "assistant").length, 1, "临时 delta 气泡被正式消息替换后不应重复");
    assert.equal(snap.messages[0].id, "m-a");
    assert.equal(snap.inbox[0].delivery, "steer");
    assert.equal(snap.running, false);
    sdk.close();
});

test("chat、queueOrSteer、decide、cancel 与队列移除全部提交 Command", async () => {
    const channel = new FakeChannel();
    const {api, submitted} = fakeApi({
        snapshot: makeSnapshot({
            pending_approval: {question_id: "qa", calls: [{key: "k", name: "sh", arguments: "{}", awaiting_decision: true}]},
            queue: {items: [{item_id: "qi", text: "q", delivery: "QUEUE"}]},
        }),
        historyPages: [{items: [], has_more: false, last_cursor: null, first_cursor: null}],
    });
    const sdk = new SessionManager({api, channel});
    await sdk.loadSession("s1");

    await sdk.chat("s1", "直接发");
    await sdk.queueOrSteer("s1", "插队引导", [], undefined, "steer");
    await sdk.decide({k: false}, "不行");
    await sdk.cancel();
    await sdk.inboxAction("qi", "remove");

    assert.equal(submitted.length, 5);
    assert.equal(submitted[0].type, "message");
    assert.equal(submitted[0].delivery, "AUTO");
    assert.equal(submitted[1].delivery, "STEER");
    assert.equal(submitted[2].type, "approval");
    assert.deepEqual(submitted[2].decisions, [{tool_call_id: "k", approved: false, message: "不行"}]);
    assert.equal(submitted[3].type, "cancel");
    assert.equal(submitted[4].target_item_id, "qi");
    sdk.close();
});

test("事件流异常断开进入重连状态并自动重连拉取快照与历史", async () => {
    const channel = new FakeChannel();
    const {api} = fakeApi({historyPages: [
        {items: [], has_more: false, last_cursor: "9", first_cursor: null},
        {items: [
            event("message.assistant", "11", {message_id: "m11", text: "恢复后的回答", tool_calls: []}, "m11"),
            event("session.status", "12", {status: "IDLE", run_id: "r12", stop_reason: "END_TURN"}, "s12"),
        ],
            has_more: false, last_cursor: "12", first_cursor: "12"},
    ]});
    const sdk = new SessionManager({api, channel, reconnectIntervalMs: 20});
    await sdk.loadSession("s1");
    await waitFor(() => channel.controllers.length === 1);

    channel.controllers[0].fail(new Error("WS closed"));
    await waitFor(() => sdk.getSnapshot().reconnecting);
    await waitFor(() => channel.controllers.length >= 2, 2000);

    assert.ok(channel.openCalls >= 1);
    await waitFor(() => !sdk.getSnapshot().reconnecting);
    assert.equal(sdk.getSnapshot().messages.at(-1)?.role, "assistant");

    assert.equal(sdk.getSnapshot().messages.some(m => m.text === "恢复后的回答"), true);
    sdk.close();
});

test("channel 连接状态回调与 branchFromMessage 的用户消息序号映射", async () => {
    const channel = new FakeChannel();
    const {api, createdSpecs} = fakeApi({
        historyPages: [{items: [
            event("message.user", "1", {message_id: "u1", text: "第一条"}),
            event("message.assistant", "2", {message_id: "a1", text: "回答"}),
            event("message.user", "3", {message_id: "u2", text: "第二条"}),
        ], last_cursor: "3", first_cursor: "1", has_more: false}],
    });
    const sdk = new SessionManager({api, channel});
    channel.emitConnection("reconnecting", 2);
    assert.equal(sdk.getSnapshot().channelState, "reconnecting");
    assert.equal(sdk.getSnapshot().reconnectAttempt, 2);

    await sdk.loadSession("s1");
    await sdk.branchFromMessage("u2");
    assert.deepEqual(createdSpecs[0], {sourceSessionId: "s1", userMessageIndex: 1});

    sdk.close();
    assert.equal(channel.controllers[0].returned, true);
});


test("回归：未 loadSession 的新会话直接 chat 首轮消息也会先建立流再发命令", async () => {
    const channel = new FakeChannel();
    const {api, submitted} = fakeApi({historyPages: [{items: [], has_more: false, last_cursor: null, first_cursor: null}]});
    const sdk = new SessionManager({api, channel, reconnectIntervalMs: 50});

    await sdk.chat("brand-new-sid", "第一条消息");
    assert.equal(submitted.length, 1, "首轮 chat 必须提交命令");
    assert.equal(channel.streamPaths.length, 1, "chat 后必须已经启动事件流订阅");
    assert.ok(channel.streamPaths[0].includes("/v1/ai/sessions/brand-new-sid/stream"));
    assert.equal(channel.controllers.length, 1);
    assert.equal(channel.controllers[0].path.includes("brand-new-sid"), true);

    // 模拟服务端推流事件，UI 应实时响应无需刷新
    channel.controllers[0].push(event("message.user", "1", {message_id: "u1", text: "第一条消息"}, "e1"));
    channel.controllers[0].push(event("session.status", "2", {status: "RUNNING", run_id: "r1", stop_reason: null}, "s1"));
    channel.controllers[0].push(event("llm.text.delta", null, {text: "实时"}, "r1"));
    await waitFor(() => sdk.getSnapshot().messages.some(m => m.text.includes("实时")));
    channel.controllers[0].push(event("message.assistant", "3", {message_id: "a1", text: "实时回复"}, "m-a1"));
    channel.controllers[0].push(event("session.status", "4", {status: "IDLE", run_id: "r1", stop_reason: "END_TURN"}, "s2"));
    await waitFor(() => sdk.getSnapshot().messages.some(m => m.text === "实时回复" && m.status === "complete"));
    assert.equal(sdk.getSnapshot().messages.filter(m => m.role === "assistant").length, 1);
    sdk.close();
});

test("回归：bindRemote 触发的 loadSession 与首轮 chat 并发时只加载一次且不丢订阅", async () => {
    const channel = new FakeChannel();
    let historyCalls = 0;
    const {api, submitted} = fakeApi({historyPages: [{items: [], has_more: false, last_cursor: null, first_cursor: null}]});
    const origHistory = api.history;
    api.history = async (...args) => { historyCalls++; await new Promise(r => setTimeout(r, 30)); return origHistory(...args); };
    const sdk = new SessionManager({api, channel, reconnectIntervalMs: 50});

    await Promise.all([
        sdk.loadSession("race-sid"),
        sdk.chat("race-sid", "并发首条"),
    ]);
    // bindRemote 随后再次触发 loadSession，不应重置已建立的订阅
    await sdk.loadSession("race-sid");

    assert.equal(historyCalls, 1, "并发 loadSession 与 chat 不应重复拉取历史或互相取消");
    assert.equal(submitted.length, 1);
    assert.equal(channel.controllers.length, 1, "只应有一条活跃事件流");
    assert.equal(channel.controllers[0].path.includes("race-sid"), true);

    channel.controllers[0].push(event("message.assistant", "1", {message_id: "ma", text: "并发回复"}, "ma"));
    await waitFor(() => sdk.getSnapshot().messages.some(m => m.text === "并发回复"));
    assert.equal(channel.controllers[0].returned, false, "后到的重复 loadSession 不能关掉已有流");
    sdk.close();
});

test("ChannelResponseError 可用于表达流状态错误码", () => {
    const err = new ChannelResponseError(404, "不存在", "SESSION_NOT_FOUND");
    assert.equal(err.statusCode, 404);
    assert.equal(err.code, "SESSION_NOT_FOUND");
});
