/// <reference lib="dom" />

/**
 * 通道框架的 TS 版本，组件命名与 Java 侧一致：
 *
 *   ChannelExchange          入站请求包装：原始参数 + writer
 *   ChannelDispatcher        入站：按 method + path 分发到本地 handler
 *   ChannelRequester         出站：主动 request / stream
 *   ChannelWebSocketHandler  唯一的 WebSocket 适配器
 *
 * 典型用法（客户端接收服务端请求）：
 *
 *   const channel = new ChannelWebSocketHandler("ws://127.0.0.1:10001/v1/channel/ai");
 *   channel.on("POST", "/client/tool_confirmation", async request => {
 *     return { decision: "allowed" };
 *   });
 *
 * 主动请求服务端：
 *
 *   const body = await channel.requester().request("GET", "/client/ping");
 *
 * Node 22+ 自带全局 WebSocket；更早版本可以：
 *   globalThis.WebSocket = require("ws");
 */

export type ChannelParameters = {
    requestId: string;
    method: string;
    path: string;
    headers: Record<string, string>;
    body: unknown;
};

/** 把一帧写回通道。 */
export type ChannelWriter = (frame: Record<string, unknown>) => void;

export type ChannelHandler = (
    parameters: ChannelParameters,
) => unknown | Promise<unknown>;

/** 入站请求包装对象：原始参数 + 写回通道。 */
export class ChannelExchange {

    constructor(
        readonly parameters: ChannelParameters,
        readonly writer: ChannelWriter,
    ) {
    }
}

type Pending = {
    resolve?: (value: unknown) => void;
    reject?: (error: Error) => void;
    queue?: ChannelResponse[];
    waiters?: Array<() => void>;
    done?: boolean;
    error?: Error;
};

export type ChannelResponse = {
    response_id: string;
    path: string;
    headers: Record<string, unknown>;
    body: unknown;
};

/**
 * 入站分发组件：不依赖 WebSocket。
 * 传输层负责构造 ChannelExchange，这里只负责查找 handler、执行、写回。
 */
export class ChannelDispatcher {

    private readonly handlers = new Map<string, ChannelHandler>();

    on(method: string, path: string, handler: ChannelHandler): this {
        this.handlers.set(key(method, path), handler);
        return this;
    }

    async handle(exchange: ChannelExchange): Promise<void> {
        const {parameters, writer} = exchange;
        const requestId = parameters.requestId;
        const path = parameters.path;
        if (!requestId || !path) {
            return;
        }

        const method = (parameters.method || "GET").toUpperCase();
        const handler = this.handlers.get(key(method, path));
        if (!handler) {
            writer(responseFrame(requestId, path, 404, {
                error_code: "NOT_FOUND",
                error_message: `没有匹配的客户端处理器: ${method} ${path}`,
            }));
            return;
        }

        try {
            const result = await handler(parameters);

            if (isAsyncIterable(result)) {
                for await (const item of result) {
                    const event = sseEvent(item);
                    writer(streamFrame(requestId, path, 206, event.eventType, false, event.body));
                }
                writer(streamFrame(requestId, path, 200, "complete", true, null));
                return;
            }

            writer(responseFrame(requestId, path, 200, result ?? null));
        } catch (error) {
            writer(responseFrame(requestId, path, 500, {
                error_code: "CLIENT_HANDLER_ERROR",
                error_message: error instanceof Error ? error.message : String(error),
            }));
        }
    }
}

/**
 * 出站组件：绑定一条通道，主动发 request 并等待 response。
 * 不依赖 WebSocket；只持有一个 ChannelWriter。
 */
export class ChannelRequester {

    private readonly pending = new Map<string, Pending>();

    constructor(private readonly writer: ChannelWriter) {
    }

    async request(
        method: string,
        path: string,
        body: unknown = {},
        headers: Record<string, string> = {},
    ): Promise<unknown> {
        const id = nextRequestId();
        return new Promise<unknown>((resolve, reject) => {
            this.pending.set(id, {resolve, reject});
            try {
                this.writer(requestFrame(id, method, path, headers, body));
            } catch (error) {
                this.pending.delete(id);
                reject(error);
            }
        });
    }

    async *stream(
        method: string,
        path: string,
        body: unknown = {},
        headers: Record<string, string> = {},
    ): AsyncGenerator<ChannelResponse> {
        const id = nextRequestId();
        const pending: Pending = {queue: [], waiters: [], done: false};
        this.pending.set(id, pending);
        try {
            this.writer(requestFrame(id, method, path, headers, body));
        } catch (error) {
            this.pending.delete(id);
            throw error;
        }

        while (true) {
            if (pending.queue && pending.queue.length > 0) {
                yield pending.queue.shift()!;
                continue;
            }
            if (pending.done) {
                if (pending.error) throw pending.error;
                return;
            }
            await new Promise<void>(resolve => pending.waiters!.push(resolve));
        }
    }

    /** 收到 response 帧；返回 true 表示命中了未完成请求。 */
    acceptResponse(frame: ChannelResponse): boolean {
        const id = frame.response_id;
        if (!id) return false;

        const pending = this.pending.get(id);
        if (!pending) return false;

        const headers = frame.headers ?? {};
        const status = Number(headers.status_code ?? 200);
        const finalFrame = headers.is_final !== false;

        if (pending.queue) {
            pending.queue.push(frame);
            pending.waiters?.splice(0).forEach(wake => wake());

            if (finalFrame) {
                pending.done = true;
                if (status >= 400) {
                    pending.error = new Error(errorMessage(frame));
                }
                pending.waiters?.splice(0).forEach(wake => wake());
                this.pending.delete(id);
            }
            return true;
        }

        if (!finalFrame) return false;
        this.pending.delete(id);
        if (status >= 400) {
            pending.reject?.(new Error(errorMessage(frame)));
        } else {
            pending.resolve?.(frame.body);
        }
        return true;
    }

    /** 连接关闭时唤醒所有等待者。 */
    close(reason: string): void {
        for (const [id, pending] of this.pending) {
            if (pending.queue) {
                pending.error = new Error(reason);
                pending.done = true;
                pending.waiters?.splice(0).forEach(wake => wake());
            } else {
                pending.reject?.(new Error(reason));
            }
            this.pending.delete(id);
        }
    }
}

/**
 * 唯一的 WebSocket 适配器：
 *   - 连接 /v1/channel/ai；
 *   - 收到的 request 帧解析成 ChannelExchange，交给 ChannelDispatcher；
 *   - 收到的 response 帧交给绑定的 ChannelRequester；
 *   - 提供 requester() 获取绑定当前连接的主动请求器（单例）。
 */
export class ChannelWebSocketHandler {

    private readonly socket: WebSocket;
    private readonly dispatcher = new ChannelDispatcher();
    private readonly requesterInstance: ChannelRequester;
    private readonly opened: Promise<void>;
    private readonly pendingFrames: Record<string, unknown>[] = [];

    constructor(url: string, protocols?: string | string[]) {
        this.socket = new WebSocket(url, protocols);
        this.requesterInstance = new ChannelRequester(frame => this.send(frame));
        this.opened = new Promise<void>((resolve, reject) => {
            this.socket.addEventListener("open", () => {
                this.flush();
                resolve();
            }, {once: true});
            this.socket.addEventListener("error", () => {
                this.requesterInstance.close("WebSocket 连接失败");
                reject(new Error("WebSocket 连接失败"));
            }, {once: true});
        });
        // 允许调用方不 await open()，避免产生 unhandled rejection。
        void this.opened.catch(() => undefined);
        this.socket.addEventListener("message", event => this.onMessage(event));
        this.socket.addEventListener("close",
            () => this.requesterInstance.close("WebSocket 已关闭"));
    }

    /** 等待连接建立；不 await 也可以，发送会先入队。 */
    open(): Promise<void> {
        return this.opened;
    }

    /** 注册服务端请求的本地处理器。 */
    on(method: string, path: string, handler: ChannelHandler): this {
        this.dispatcher.on(method, path, handler);
        return this;
    }

    /** 获取绑定当前连接的主动请求器；同一个连接始终返回同一实例。 */
    requester(): ChannelRequester {
        return this.requesterInstance;
    }

    close(): void {
        this.socket.close();
    }

    private onMessage(event: MessageEvent): void {
        if (typeof event.data !== "string") return;

        let frame: Record<string, unknown>;
        try {
            frame = JSON.parse(event.data);
        } catch {
            return;
        }

        if (frame.frame_type === "request") {
            void this.dispatcher.handle(this.exchange(frame));
            return;
        }
        if (frame.frame_type === "response") {
            this.requesterInstance.acceptResponse(frame as unknown as ChannelResponse);
        }
    }

    /** 把原始帧解析成入站包装对象。 */
    private exchange(frame: Record<string, unknown>): ChannelExchange {
        const method = (stringValue(frame.method) ?? "GET").toUpperCase();
        return new ChannelExchange({
            requestId: stringValue(frame.request_id) ?? "",
            method,
            path: stringValue(frame.path) ?? "",
            headers: stringRecord(frame.headers),
            body: frame.body,
        }, outgoing => this.send(outgoing));
    }

    private send(frame: Record<string, unknown>): void {
        if (this.socket.readyState === WebSocket.OPEN) {
            this.socket.send(JSON.stringify(frame));
            return;
        }
        if (this.socket.readyState === WebSocket.CONNECTING) {
            // 连接还没建立，先入队，open 后按顺序发出。
            this.pendingFrames.push(frame);
            return;
        }
        throw new Error("WebSocket 未连接");
    }

    private flush(): void {
        const frames = this.pendingFrames.splice(0);
        for (const frame of frames) {
            this.socket.send(JSON.stringify(frame));
        }
    }
}

function requestFrame(
    id: string,
    method: string,
    path: string,
    headers: Record<string, string>,
    body: unknown,
): Record<string, unknown> {
    return {
        frame_type: "request",
        request_id: id,
        method,
        path,
        headers,
        body,
    };
}

function responseFrame(
    requestId: string,
    path: string,
    statusCode: number,
    body: unknown,
): Record<string, unknown> {
    return {
        frame_type: "response",
        response_id: requestId,
        path,
        headers: {
            status_code: statusCode,
            content_type: "application/json",
            is_final: true,
        },
        body,
    };
}

function streamFrame(
    requestId: string,
    path: string,
    statusCode: number,
    eventType: string,
    finalFrame: boolean,
    body: unknown,
): Record<string, unknown> {
    return {
        frame_type: "response",
        response_id: requestId,
        path,
        headers: {
            status_code: statusCode,
            content_type: "application/json",
            event_type: eventType,
            is_final: finalFrame,
        },
        body,
    };
}

function isAsyncIterable(value: unknown): value is AsyncIterable<unknown> {
    return !!value
        && typeof (value as AsyncIterable<unknown>)[Symbol.asyncIterator] === "function";
}

function sseEvent(item: unknown): { eventType: string; body: unknown } {
    if (item && typeof item === "object" && "event" in item) {
        const value = item as { event?: string; data?: unknown };
        return {
            eventType: value.event && value.event.length > 0 ? value.event : "message",
            body: value.data,
        };
    }
    return {eventType: "message", body: item};
}

function key(method: string, path: string): string {
    return `${method.toUpperCase()} ${path}`;
}

function stringValue(value: unknown): string | undefined {
    return typeof value === "string" && value.length > 0 ? value : undefined;
}

function stringRecord(value: unknown): Record<string, string> {
    if (!value || typeof value !== "object") return {};
    const result: Record<string, string> = {};
    for (const [key, item] of Object.entries(value as Record<string, unknown>)) {
        result[key] = String(item);
    }
    return result;
}

function errorMessage(frame: ChannelResponse): string {
    const body = frame.body;
    if (body && typeof body === "object" && "error_message" in body) {
        return String((body as Record<string, unknown>).error_message);
    }
    return `通道请求失败: ${JSON.stringify(body)}`;
}

function nextRequestId(): string {
    if (typeof crypto !== "undefined" && "randomUUID" in crypto) {
        return crypto.randomUUID();
    }
    return `${Date.now()}-${Math.random().toString(16).slice(2)}`;
}
