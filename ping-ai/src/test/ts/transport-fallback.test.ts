import assert from "node:assert/strict";
import {test} from "node:test";
import {RestfulChannel} from "../../main/js/src/channel/restfulChannel";
import {FallbackChannel} from "../../main/js/src/channel/fallbackChannel";
import {ChannelResponseError, type Channel, type ChannelResponse} from "../../main/js/src/sdk/channel";
import {createSessionApi} from "../../main/js/src/sdk/session-api";
import {createThreadListAdapter} from "../../main/js/src/adapters/thread-list-adapter";
import {ChannelRemoteError, ChannelRequester} from "../../main/ts/channel-client";

function mockChannel(partial: Partial<Channel>): Channel {
    return {
        open: async () => undefined,
        request: async () => undefined,
        stream: async function* () {},
        close: () => undefined,
        ...partial,
    };
}

async function collect(source: AsyncIterable<ChannelResponse>): Promise<ChannelResponse[]> {
    const items: ChannelResponse[] = [];
    for await (const item of source) {
        items.push(item);
    }
    return items;
}

test("ChannelRequester 非流式错误保留 statusCode 与业务 code", async () => {
    const sent: Array<Record<string, unknown>> = [];
    const requester = new ChannelRequester(frame => {
        sent.push(frame);
    });
    const pending = requester.request("POST", "/v1/ai/sessions/1/messages", {text: "hi"});

    requester.acceptResponse({
        response_id: String(sent[0].request_id),
        path: "/v1/ai/sessions/1/messages",
        headers: {status_code: 409, is_final: true},
        body: {error_code: "AGENT_BUSY", error_message: "会话正在运行"},
    });

    await assert.rejects(pending, error => {
        assert.ok(error instanceof ChannelRemoteError);
        assert.equal(error.statusCode, 409);
        assert.equal(error.code, "AGENT_BUSY");
        return true;
    });
});

test("RestfulChannel.request 解析 JSON 与统一错误结构", async () => {
    const calls: string[] = [];
    const rest = new RestfulChannel({
        baseUrl: "",
        fetch: async (input, init) => {
            calls.push(`${init?.method ?? "GET"} ${String(input)}`);
            if (String(input).includes("missing")) {
                return new Response(JSON.stringify({
                    error_code: "SESSION_NOT_FOUND",
                    error_message: "会话不存在",
                }), {status: 404, headers: {"Content-Type": "application/json"}});
            }
            return new Response(JSON.stringify({id: "s1"}), {
                status: 200,
                headers: {"Content-Type": "application/json"},
            });
        },
    });

    assert.deepEqual(await rest.request("GET", "/v1/ai/sessions/s1"), {id: "s1"});
    assert.equal(calls[0], "GET /v1/ai/sessions/s1");
    await assert.rejects(rest.request("GET", "/v1/ai/sessions/missing"), error => {
        assert.ok(error instanceof ChannelResponseError);
        assert.equal(error.statusCode, 404);
        assert.equal(error.code, "SESSION_NOT_FOUND");
        return true;
    });
});

test("RestfulChannel.stream 解析跨 chunk 的标准 SSE 帧并补终止帧", async () => {
    const sse = ": ping\r\n" +
        "event: llm.text.delta\r\ndata: {\"type\":\"llm.text.delta\",\"payload\":{\"text\":\"你\"}}\r\n\r\n" +
        "data: {\"type\":\"llm.text.delta\",\"payload\":{\"text\":\"好\"}}\n\n";
    const midpoint = 31;
    const stream = new ReadableStream<Uint8Array>({
        start(controller) {
            const bytes = new TextEncoder().encode(sse);
            controller.enqueue(bytes.slice(0, midpoint));
            controller.enqueue(bytes.slice(midpoint));
            controller.close();
        },
    });
    const rest = new RestfulChannel({
        fetch: async () => new Response(stream, {
            status: 200,
            headers: {"Content-Type": "text/event-stream;charset=UTF-8"},
        }),
    });

    const frames = await collect(rest.stream("POST", "/v1/ai/sessions/s1/messages", {text: "hi"}));
    assert.equal(frames.length, 3);
    assert.equal((frames[0].body as {payload: {text: string}}).payload.text, "你");
    assert.equal((frames[1].body as {payload: {text: string}}).payload.text, "好");
    assert.equal(frames[2].headers.is_final, true);
});

test("FallbackChannel.request 支持 WS->REST 与 REST->WS 双向回退且区分业务错误", async () => {
    const ws = mockChannel({
        request: async () => {
            throw new Error("WS closed");
        },
    });
    let restCalls = 0;
    const rest = mockChannel({
        request: async () => {
            restCalls++;
            return {via: "rest"};
        },
    });
    const channel = new FallbackChannel(ws, rest);
    assert.deepEqual(await channel.request("GET", "/v1/ai/sessions"), {via: "rest"});
    assert.deepEqual(await channel.request("GET", "/v1/ai/sessions"), {via: "rest"});
    assert.equal(restCalls, 2, "回退后粘性使用当前可用通道，直到主通道重连成功");

    let secondaryCalled = false;
    const businessErrorChannel = new FallbackChannel(
        mockChannel({
            request: async () => {
                throw new ChannelResponseError(409, "忙", "AGENT_BUSY");
            },
        }),
        mockChannel({
            request: async () => {
                secondaryCalled = true;
                return {};
            },
        }),
    );
    await assert.rejects(businessErrorChannel.request("POST", "/x"), error => {
        assert.ok(error instanceof ChannelResponseError);
        assert.equal(error.statusCode, 409);
        return true;
    });
    assert.equal(secondaryCalled, false, "业务 409 不允许换协议重试");

    const restToWs = new FallbackChannel(
        mockChannel({
            request: async () => {
                throw new Error("HTTP connection refused");
            },
        }),
        mockChannel({
            request: async () => ({via: "ws"}),
        }),
    );
    assert.deepEqual(await restToWs.request("GET", "/x"), {via: "ws"});
});

test("FallbackChannel.stream 仅在未产出数据前回退，避免重复发送消息", async () => {
    let restStreamCalls = 0;
    const rest = mockChannel({
        stream: async function* () {
            restStreamCalls++;
            yield {responseId: "r", path: "/p", headers: {status_code: 200, is_final: false}, body: {n: 1}};
            yield {responseId: "r", path: "/p", headers: {status_code: 200, is_final: true}, body: null};
        },
    });

    const offlineWs = mockChannel({
        open: async () => {
            throw new Error("WS offline before connect");
        },
        stream: async function* () {
            throw new Error("不应在 open 失败后调用 WS stream");
        },
    });
    const fallback = new FallbackChannel(offlineWs, rest);
    const frames = await collect(fallback.stream("POST", "/p", {}));
    assert.equal(frames.length, 2);
    assert.equal(restStreamCalls, 1);

    restStreamCalls = 0;
    const brokenMidStreamWs = mockChannel({
        stream: async function* () {
            yield {responseId: "w", path: "/p", headers: {status_code: 206, is_final: false}, body: {partial: true}};
            throw new Error("WS lost mid turn");
        },
    });
    const midStreamFallback = new FallbackChannel(brokenMidStreamWs, rest);
    await assert.rejects(() => collect(midStreamFallback.stream("POST", "/p", {})));
    assert.equal(restStreamCalls, 0, "已产出业务帧后失败不能换协议重新发消息");

    let postOpenErrorRestCalls = 0;
    const postOpenDropWs = mockChannel({
        stream: async function* () {
            throw new Error("open 成功但尚未收到首帧就断线");
        },
    });
    const postOpenGuard = new FallbackChannel(postOpenDropWs, mockChannel({
        stream: async function* () {
            postOpenErrorRestCalls++;
        },
    }));
    await assert.rejects(() => collect(postOpenGuard.stream("POST", "/p", {})));
    assert.equal(postOpenErrorRestCalls, 0, "WS open 成功后的网络断流不能盲目换协议重发 POST，防止服务端已入队重复消息");

    const missingRouteWs = mockChannel({
        stream: async function* () {
            yield {
                responseId: "w", path: "/p",
                headers: {status_code: 404, is_final: true},
                body: {error_code: "NOT_FOUND", error_message: "没有匹配的通道"},
            };
        },
    });
    const routeFallback = new FallbackChannel(missingRouteWs, rest);
    const routeFrames = await collect(routeFallback.stream("POST", "/p", {}));
    assert.equal(routeFrames[0].body && (routeFrames[0].body as {n?: number}).n, 1);
    assert.equal(restStreamCalls, 1);
});

test("thread-list-adapter 草稿权限规则透传给创建会话接口", async () => {
    const received: Array<Record<string, unknown>> = [];
    const api = createSessionApi({
        transport: {
            request: async (_method, _path, body) => {
                received.push(body as Record<string, unknown>);
                return {
                    session_id: "s1",
                    metadata: {title: "新会话", archived: false, created_at: "2026-01-01T00:00:00Z", expires_at: null},
                    config: {agent_id: null, tool_confirmations: {}},
                    state: {type: "IDLE", queue_paused: false},
                };
            },
        },
    });
    const adapter = createThreadListAdapter({
        sessionApi: api,
        getDraftConfig: () => ({
            permissionRules: [{tool: "shell", resource: "git *", effect: "allow"}],
        }),
    });
    await adapter.initialize("local-1");
    assert.deepEqual(received[0].permission_rules, [{tool: "shell", resource: "git *", effect: "allow"}]);
});

const snapshotWire = (overrides: Record<string, unknown> = {}) => ({
    session_id: "s1",
    metadata: {title: "会话", archived: false, created_at: "2026-01-01T00:00:00Z", expires_at: null},
    config: {agent_id: 3, model_id: 4, tool_confirmations: {}},
    state: {type: "IDLE", stop_reason: "STOPPED", queue_paused: false},
    ...overrides,
});

test("SessionApi 通过 Configure 命令更新配置并读取 SessionSnapshot", async () => {
    const calls: Array<{method: string; path: string; body?: Record<string, unknown>}> = [];
    const api = createSessionApi({
        transport: {
            request: async (method, path, body) => {
                calls.push({method, path, body: body as Record<string, unknown>});
                const wire = snapshotWire();
                if (body && typeof (body as Record<string, unknown>).title === "string") {
                    wire.metadata = {...wire.metadata, title: (body as Record<string, unknown>).title as string};
                }
                return wire;
            },
        },
    });

    const updated = await api.updateSession("s1", {title: "新标题", reasoningEffort: "high", agentId: null});
    assert.equal(calls[0].method, "PUT");
    assert.equal(calls[0].path, "/v1/ai/sessions/s1");
    assert.equal(calls[0].body?.type, "configure");
    assert.equal(calls[0].body?.title, "新标题");
    assert.deepEqual(calls[0].body?.values, {"runtime.reasoning_effort": "high"});
    assert.deepEqual(calls[0].body?.clear, ["agent.default_id"]);
    assert.equal(updated.title, "新标题");

    const state = await api.snapshot("s1");
    assert.deepEqual(calls[1], {method: "GET", path: "/v1/ai/sessions/s1", body: undefined});
    assert.equal(state.state.type, "IDLE");
    assert.equal(state.state.stop_reason, "STOPPED");
});

test("SessionApi 以 Command 提交消息并读取 TimelineEvent 历史页", async () => {
    const calls: Array<{method: string; path: string; body?: Record<string, unknown>}> = [];
    const api = createSessionApi({
        transport: {
            request: async (method, path, body) => {
                calls.push({method, path, body: body as Record<string, unknown>});
                if (path.includes("/commands")) {
                    return {type: "STARTED", command_id: "cmd-1", turn_id: "t1"};
                }
                if (path.includes("/history")) {
                    return {items: [{type: "message.user", id: "e1", cursor: "7", body: {text: "hi"}}],
                        first_cursor: "7", last_cursor: "7", has_more: false};
                }
                return {total: 1, items: [snapshotWire()]};
            },
        },
    });

    const ack = await api.submit("s1", {type: "message", text: "hi", command_id: "cmd-1"});
    assert.equal(ack.turn_id, "t1");
    assert.equal(calls[0].path, "/v1/ai/sessions/s1/commands");
    assert.equal(calls[0].body?.type, "message");

    const page = await api.history("s1", "6", 10);
    assert.equal(page.items[0].cursor, "7");
    assert.equal(calls[1].path, "/v1/ai/sessions/s1/history?limit=10&direction=forward&cursor=6");

    const list = await api.findSessions(1, 20);
    assert.equal(list.total, 1);
    assert.equal(list.items[0].agentId, 3);
    assert.equal(list.items[0].modelId, 4);
    assert.equal(calls[2].path, "/v1/ai/sessions?offset=1&limit=20");
});
