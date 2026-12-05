import {pathToFileURL} from "node:url";
import {randomUUID} from "node:crypto";

const [clientModulePath, portText, countText] = process.argv.slice(2);
if (!clientModulePath || !portText || !countText) {
    console.error("usage: node channel-e2e.mjs <client.mjs> <port> <clients>");
    process.exit(2);
}

const port = Number(portText);
const count = Number(countText);
const {ChannelWebSocketHandler} = await import(pathToFileURL(clientModulePath).href);

const clients = [];

try {
    for (let index = 0; index < count; index++) {
        const channel = new ChannelWebSocketHandler(`ws://127.0.0.1:${port}/v1/channel/ai`);
        // 每个客户端返回自己的标记，服务端如果串会话，callback 结果会立刻不一致。
        channel.on("POST", "/client/tool_confirmation", async request => {
            const body = request.body ?? {};
            return {
                decision: `allowed-${index}`,
                client: body.client,
                nonce: body.nonce,
                seq: body.seq,
            };
        });
        channel.on("POST", "/client/fail", async () => {
            throw new Error("client boom");
        });
        clients.push({index, nonce: randomUUID(), channel});
    }

    // 故意不先 await open：验证 CONNECTING 阶段发送会入队，而不是被静默丢弃。
    const sessionRequests = clients.map(client =>
        client.channel.requester().request("GET", "/test/session"));
    await Promise.all(clients.map(client => client.channel.open()));

    const results = await Promise.all(clients.map(async (client, index) => {
        const session = await sessionRequests[index];
        const echoes = await Promise.all([0, 1, 2].map(seq =>
            client.channel.requester().request("POST", "/test/echo", {
                client: client.index,
                nonce: client.nonce,
                seq,
            })));
        const callbacks = await Promise.all([0, 1].map(seq =>
            client.channel.requester().request("POST", "/test/callback", {
                client: client.index,
                nonce: client.nonce,
                seq,
            })));
        return {index: client.index, nonce: client.nonce, session, echoes, callbacks};
    }));

    const sessionIds = results.map(result => result.session?.session_id);
    assert(sessionIds.every(id => typeof id === "string" && id.length > 0),
        `存在空 session id: ${JSON.stringify(sessionIds)}`);
    assert(new Set(sessionIds).size === count,
        `session id 不唯一: ${JSON.stringify(sessionIds)}`);

    for (const result of results) {
        result.echoes.forEach((echo, seq) => {
            assert(echo?.client === result.index,
                `echo client 不匹配: ${JSON.stringify(echo)}`);
            assert(echo?.nonce === result.nonce,
                `echo nonce 不匹配: ${JSON.stringify(echo)}`);
            assert(echo?.seq === seq,
                `echo seq 不匹配: ${JSON.stringify(echo)}`);
        });

        result.callbacks.forEach((callback, seq) => {
            assert(callback?.decision === `allowed-${result.index}`,
                `callback 串会话或返回错误: ${JSON.stringify(callback)}`);
            assert(callback?.client === result.index,
                `callback client 不匹配: ${JSON.stringify(callback)}`);
            assert(callback?.nonce === result.nonce,
                `callback nonce 不匹配: ${JSON.stringify(callback)}`);
            assert(callback?.seq === seq,
                `callback seq 不匹配: ${JSON.stringify(callback)}`);
        });
    }

    // 同一个连接上的服务端 Flux -> 多帧响应。
    const streamFrames = [];
    for await (const frame of clients[0].channel.requester().stream("GET", "/test/stream")) {
        streamFrames.push(frame);
    }
    assert(streamFrames.length === 4,
        `流式帧数不对: ${streamFrames.length}`);
    assert(streamFrames[0].body === "chunk-1"
        && streamFrames[1].body === "chunk-2"
        && streamFrames[2].body === "chunk-3",
        `流式 body 不对: ${JSON.stringify(streamFrames.map(frame => frame.body))}`);
    assert(streamFrames[3].headers?.is_final === true,
        `流式最后一帧不是 final: ${JSON.stringify(streamFrames[3])}`);

    // 特殊 body：null、空对象、Unicode、嵌套、长字符串。
    const specialBodies = [
        null,
        {},
        {text: "中文😀\n\t\"quote\" \\ slash"},
        {nested: {list: [1, 2, 3], flag: true, nothing: null}, number: 1.5},
        {long: "x".repeat(4096)},
    ];
    for (const body of specialBodies) {
        const echoed = await clients[0].channel.requester().request(
            "POST", "/test/echo", body);
        assertJsonEqual(echoed, body,
            `特殊 body 回显不一致: ${JSON.stringify(body)}`);
    }

    // 数组 body 无法转换成 Map，应返回 400 并让调用方失败。
    let arrayRejected = false;
    try {
        await clients[0].channel.requester().request("POST", "/test/echo", [1, 2, 3]);
    } catch {
        arrayRejected = true;
    }
    assert(arrayRejected, "数组 body 应转换失败并返回 400");

    // 服务端 handler 异常 -> 500，错误消息回传。
    let serverError = "";
    try {
        await clients[0].channel.requester().request("GET", "/test/fail");
    } catch (error) {
        serverError = error.message;
    }
    assert(serverError.includes("server boom"),
        `服务端异常信息未回传: ${serverError}`);

    // 客户端 handler 异常 -> 客户端 500 -> 服务端 requester 抛错 -> 最终 500。
    let clientError = "";
    try {
        await clients[0].channel.requester().request("POST", "/test/client_fail", {});
    } catch (error) {
        clientError = error.message;
    }
    assert(clientError.includes("client boom"),
        `客户端异常信息未回传: ${clientError}`);

    // 未知 path -> 404。
    let notFound = "";
    try {
        await clients[0].channel.requester().request("GET", "/test/not_found");
    } catch (error) {
        notFound = error.message;
    }
    assert(notFound.includes("没有匹配的通道"),
        `未知 path 未返回 404 信息: ${notFound}`);

    // 连接关闭后请求必须失败，不能无声挂起。
    clients[0].channel.close();
    let closedRequestRejected = false;
    try {
        await clients[0].channel.requester().request("GET", "/test/session");
    } catch {
        closedRequestRejected = true;
    }
    assert(closedRequestRejected, "连接关闭后请求应失败");

    console.log(JSON.stringify({ok: true, sessions: sessionIds}));
} catch (error) {
    console.error(error instanceof Error ? (error.stack ?? error.message) : String(error));
    process.exitCode = 1;
} finally {
    for (const client of clients) {
        try {
            client.channel.close();
        } catch {
            // ignore close error
        }
    }
}

function assert(condition, message) {
    if (!condition) {
        throw new Error(message);
    }
}

function canonical(value) {
    if (Array.isArray(value)) {
        return value.map(canonical);
    }
    if (value && typeof value === "object") {
        const result = {};
        for (const key of Object.keys(value).sort()) {
            result[key] = canonical(value[key]);
        }
        return result;
    }
    return value;
}

function assertJsonEqual(actual, expected, message) {
    assert(JSON.stringify(canonical(actual)) === JSON.stringify(canonical(expected)), message);
}

process.exit(process.exitCode ?? 0);
