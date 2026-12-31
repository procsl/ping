import {pathToFileURL} from "node:url";

const [clientModulePath, portText] = process.argv.slice(2);
if (!clientModulePath || !portText) {
    console.error("usage: node channel-reconnect-e2e.mjs <client.mjs> <port>");
    process.exit(2);
}

const {ChannelWebSocketHandler} = await import(pathToFileURL(clientModulePath).href);
const url = `ws://127.0.0.1:${Number(portText)}/v1/channel/ai`;
const channel = new ChannelWebSocketHandler(url, undefined, {
    reconnectDelayMs: 50,
    maxReconnectDelayMs: 200,
});

function assert(condition, message) {
    if (!condition) throw new Error(message);
}

try {
    await channel.open();
    const before = await channel.requester().request("GET", "/test/session");

    const firstRun = [];
    for await (const item of channel.requester().stream("GET", "/test/slow-stream")) {
        if (item.headers?.is_final) break;
        firstRun.push(item.body);
        if (firstRun.length === 2) break;
    }
    assert(firstRun.length === 2, `本地提前结束消费失败: ${JSON.stringify(firstRun)}`);

    const afterLocalStop = await channel.requester().request("GET", "/test/session");
    assert(afterLocalStop.session_id === before.session_id,
        "本地停止消费流不应断开 WebSocket 连接");

    const abortedPromise = (async () => {
        try {
            for await (const item of channel.requester().stream("GET", "/test/slow-stream")) {
                if (item.headers?.is_final) return "finished";
            }
            return "finished";
        } catch (error) {
            return `error:${error.message}`;
        }
    })();

    await new Promise(resolve => setTimeout(resolve, 120));
    const rawSocket = channel.attempt?.socket;
    assert(rawSocket, "找不到底层 WebSocket 实例");
    rawSocket.close();

    const aborted = await Promise.race([
        abortedPromise,
        new Promise(resolve => setTimeout(() => resolve("timeout"), 5000)),
    ]);
    assert(String(aborted).startsWith("error:"), `断流后流未即时失败: ${aborted}`);

    await channel.open();
    const after = await channel.requester().request("GET", "/test/session");
    assert(after.session_id && after.session_id !== before.session_id,
        `自动重连未建立新连接: before=${before.session_id} after=${after.session_id}`);

    channel.close();
    await new Promise(resolve => setTimeout(resolve, 300));
    assert(channel.attempt === null, "主动 close 后不应自动重连");

    await channel.open();
    const reopened = await channel.requester().request("GET", "/test/session");
    assert(reopened.session_id, "手动 open 重新连接失败");

    console.log(JSON.stringify({ok: true, before: before.session_id, after: after.session_id}));
} finally {
    channel.close();
}
