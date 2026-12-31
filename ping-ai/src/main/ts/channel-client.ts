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

export class ChannelRemoteError extends Error {
    constructor(
        message: string,
        readonly statusCode: number,
        readonly code?: string,
    ) {
        super(message);
        this.name = "ChannelRemoteError";
    }
}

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
                code: "NOT_FOUND",
                message: `没有匹配的客户端处理器: ${method} ${path}`,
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
                code: "CLIENT_HANDLER_ERROR",
                message: error instanceof Error ? error.message : String(error),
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

        try {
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
        } finally {
            this.pending.delete(id);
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
                    pending.error = new ChannelRemoteError(
                        errorMessage(frame), status, remoteErrorCode(frame.body));
                }
                pending.waiters?.splice(0).forEach(wake => wake());
                this.pending.delete(id);
            }
            return true;
        }

        if (!finalFrame) return false;
        this.pending.delete(id);
        if (status >= 400) {
            pending.reject?.(new ChannelRemoteError(
                errorMessage(frame), status, remoteErrorCode(frame.body)));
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

export type ChannelConnectionState =
    | "connecting"
    | "connected"
    | "reconnecting"
    | "offline"
    | "closed";

export type ChannelWebSocketOptions = {
    autoReconnect?: boolean;
    reconnectDelayMs?: number;
    maxReconnectDelayMs?: number;
    reconnectJitter?: number;
    reconnectStableMs?: number;
    heartbeatIntervalMs?: number;
    heartbeatTimeoutMs?: number;
    webSocketFactory?: (url: string, protocols?: string | string[]) => WebSocket;
    random?: () => number;
};

const WS_CONNECTING = 0;
const WS_OPEN = 1;

const NON_RETRYABLE_CLOSE_CODES = new Set([1002, 1003, 1007, 1008, 4400, 4401, 4403]);

type SocketAttempt = {
    socket: WebSocket;
    opened: Promise<void>;
    resolve: () => void;
    reject: (error: Error) => void;
    settled: boolean;
    queue: Record<string, unknown>[];
    lastRxAt: number;
    pingSentAt: number | null;
};

type ConnectionListener = (state: ChannelConnectionState, attempt: number) => void;

/**
 * 唯一的 WebSocket 适配器：
 *   - 连接 /v1/channel/ai，支持应用层 ping/pong 心跳检测半开连接；
 *   - 收到的 request 帧解析成 ChannelExchange，交给 ChannelDispatcher；
 *   - 收到的 response 帧交给跨重连复用的 ChannelRequester；
 *   - 意外断开后按带抖动的指数退避自动重连；主动 close() 不重连，后续 open() 可重新连接。
 */
export class ChannelWebSocketHandler {

    private readonly dispatcher = new ChannelDispatcher();
    private readonly requesterInstance: ChannelRequester;
    private readonly autoReconnect: boolean;
    private readonly reconnectDelayMs: number;
    private readonly maxReconnectDelayMs: number;
    private readonly reconnectJitter: number;
    private readonly reconnectStableMs: number;
    private readonly heartbeatIntervalMs: number;
    private readonly heartbeatTimeoutMs: number;
    private readonly webSocketFactory: (url: string, protocols?: string | string[]) => WebSocket;
    private readonly random: () => number;
    private readonly url: string;
    private readonly protocols?: string | string[];
    private attempt: SocketAttempt | null = null;
    private reconnectTimer: ReturnType<typeof setTimeout> | null = null;
    private stableTimer: ReturnType<typeof setTimeout> | null = null;
    private heartbeatTimer: ReturnType<typeof setInterval> | null = null;
    private reconnectAttempts = 0;
    private manualClosed = false;
    private nonRetryableClose = false;
    private networkOffline = false;
    private connectionState: ChannelConnectionState = "connecting";
    private lifecycleBound = false;
    private readonly listeners = new Set<ConnectionListener>();

    constructor(url: string,
                protocols?: string | string[],
                options: ChannelWebSocketOptions = {}) {
        this.url = url;
        this.protocols = protocols;
        this.autoReconnect = options.autoReconnect ?? true;
        this.reconnectDelayMs = Math.max(0, options.reconnectDelayMs ?? 500);
        this.maxReconnectDelayMs = Math.max(
            this.reconnectDelayMs, options.maxReconnectDelayMs ?? 10000);
        this.reconnectJitter = Math.min(1, Math.max(0, options.reconnectJitter ?? 0.3));
        this.reconnectStableMs = Math.max(0, options.reconnectStableMs ?? 5000);
        this.heartbeatIntervalMs = Math.max(0, options.heartbeatIntervalMs ?? 20000);
        this.heartbeatTimeoutMs = Math.max(100, options.heartbeatTimeoutMs ?? 10000);
        this.webSocketFactory = options.webSocketFactory
            ?? ((target, subprotocols) => subprotocols === undefined
                ? new WebSocket(target)
                : new WebSocket(target, subprotocols));
        this.random = options.random ?? Math.random;
        this.requesterInstance = new ChannelRequester(frame => this.send(frame));
        this.bindLifecycleEvents();
        void this.connect().catch(() => undefined);
    }

    /** 等待当前连接建立；断开后调用会立即发起新连接。 */
    open(): Promise<void> {
        this.manualClosed = false;
        this.nonRetryableClose = false;
        this.bindLifecycleEvents();
        if (this.attempt && this.attempt.socket.readyState === WS_OPEN) {
            this.setConnectionState("connected");
            return Promise.resolve();
        }
        if (this.attempt && this.attempt.socket.readyState === WS_CONNECTING) {
            return this.attempt.opened;
        }
        if (this.attempt) {
            const stale = this.attempt;
            this.attempt = null;
            this.clearConnectionTimers();
            this.requesterInstance.close("WebSocket 已关闭");
            this.closeQuietly(stale.socket);
        }
        this.clearReconnectTimer();
        return this.connect();
    }

    /** 注册服务端请求的本地处理器。 */
    on(method: string, path: string, handler: ChannelHandler): this {
        this.dispatcher.on(method, path, handler);
        return this;
    }

    /** 获取绑定当前连接的主动请求器；跨重连返回同一实例。 */
    requester(): ChannelRequester {
        return this.requesterInstance;
    }

    /** 订阅连接状态变化；订阅时立即回调一次当前状态。 */
    onConnectionStateChange(listener: ConnectionListener): () => void {
        this.listeners.add(listener);
        listener(this.connectionState, this.reconnectAttempts);
        return () => this.listeners.delete(listener);
    }

    /** 主动关闭并停止自动重连与心跳；之后可再次调用 open()。 */
    close(): void {
        this.manualClosed = true;
        this.clearReconnectTimer();
        this.clearConnectionTimers();
        this.unbindLifecycleEvents();
        const current = this.attempt;
        this.attempt = null;
        if (current) {
            current.queue.length = 0;
            if (!current.settled) {
                current.settled = true;
                current.reject(new Error("WebSocket 已关闭"));
            }
            this.closeQuietly(current.socket);
        }
        this.requesterInstance.close("WebSocket 已关闭");
        this.setConnectionState("closed");
    }

    private connect(): Promise<void> {
        this.clearReconnectTimer();

        let socket: WebSocket;
        try {
            socket = this.webSocketFactory(this.url, this.protocols);
        } catch (error) {
            const failure = error instanceof Error ? error : new Error(String(error));
            this.reconnectAttempts++;
            this.scheduleReconnect();
            return Promise.reject(failure);
        }

        let resolveOpened!: () => void;
        let rejectOpened!: (error: Error) => void;
        const opened = new Promise<void>((resolve, reject) => {
            resolveOpened = resolve;
            rejectOpened = reject;
        });
        void opened.catch(() => undefined);
        const now = Date.now();
        const attempt: SocketAttempt = {
            socket,
            opened,
            resolve: resolveOpened,
            reject: rejectOpened,
            settled: false,
            queue: [],
            lastRxAt: now,
            pingSentAt: null,
        };
        this.attempt = attempt;
        this.setConnectionState(this.reconnectAttempts > 0 ? "reconnecting" : "connecting");

        socket.addEventListener("open", () => {
            if (this.attempt !== attempt) {
                this.closeQuietly(socket);
                return;
            }
            attempt.lastRxAt = Date.now();
            try {
                this.flush(attempt);
            } catch (error) {
                this.failAttempt(attempt, error instanceof Error ? error.message : "WebSocket 发送失败");
                return;
            }
            if (!attempt.settled) {
                attempt.settled = true;
                attempt.resolve();
            }
            this.setConnectionState("connected");
            this.scheduleStableReset(attempt);
            this.startHeartbeat(attempt);
        });

        socket.addEventListener("message", event => {
            if (this.attempt !== attempt) return;
            attempt.lastRxAt = Date.now();
            attempt.pingSentAt = null;
            this.onMessage(event);
        });

        socket.addEventListener("error", () => {
            if (this.attempt !== attempt || attempt.socket.readyState === WS_OPEN) {
                return;
            }
            this.failAttempt(attempt, "WebSocket 连接失败");
        });

        socket.addEventListener("close", event => {
            const code = typeof (event as CloseEvent)?.code === "number"
                ? (event as CloseEvent).code : undefined;
            const nonRetryable = code !== undefined && NON_RETRYABLE_CLOSE_CODES.has(code);
            this.failAttempt(
                attempt,
                nonRetryable ? `WebSocket 已拒绝连接 (${code})` : "WebSocket 已关闭",
                nonRetryable,
            );
        });

        return opened;
    }

    private failAttempt(attempt: SocketAttempt, reason: string, nonRetryable = false): void {
        if (this.attempt !== attempt) return;
        this.attempt = null;
        this.clearConnectionTimers();
        attempt.queue.length = 0;
        this.requesterInstance.close(reason);
        if (!attempt.settled) {
            attempt.settled = true;
            attempt.reject(new Error(reason));
        }
        this.closeQuietly(attempt.socket);

        if (this.manualClosed) {
            this.setConnectionState("closed");
            return;
        }
        if (nonRetryable) {
            this.nonRetryableClose = true;
            this.setConnectionState("closed");
            return;
        }
        this.reconnectAttempts++;
        this.scheduleReconnect();
    }

    private scheduleReconnect(): void {
        if (!this.autoReconnect || this.manualClosed || this.nonRetryableClose
            || this.reconnectTimer !== null || this.attempt) {
            return;
        }
        if (this.networkOffline) {
            this.setConnectionState("offline");
            return;
        }
        const windowMs = Math.min(
            this.maxReconnectDelayMs,
            this.reconnectDelayMs * (2 ** Math.min(Math.max(this.reconnectAttempts - 1, 0), 10)));
        const delay = Math.max(
            0, Math.round(windowMs * (1 - this.reconnectJitter * this.random())));
        const timer = setTimeout(() => {
            this.reconnectTimer = null;
            if (!this.manualClosed && !this.nonRetryableClose && !this.networkOffline && !this.attempt) {
                void this.connect().catch(() => undefined);
            }
        }, delay);
        this.unrefTimer(timer);
        this.reconnectTimer = timer;
        this.setConnectionState("reconnecting");
    }

    private scheduleStableReset(attempt: SocketAttempt): void {
        if (this.reconnectStableMs === 0) {
            this.reconnectAttempts = 0;
            this.emitConnectionState();
            return;
        }
        const timer = setTimeout(() => {
            if (this.attempt === attempt && attempt.socket.readyState === WS_OPEN) {
                this.reconnectAttempts = 0;
                this.emitConnectionState();
            }
        }, this.reconnectStableMs);
        this.unrefTimer(timer);
        this.stableTimer = timer;
    }

    private startHeartbeat(attempt: SocketAttempt): void {
        if (this.heartbeatIntervalMs <= 0) return;
        const tickMs = Math.max(10, Math.min(this.heartbeatIntervalMs, this.heartbeatTimeoutMs));
        const timer = setInterval(() => {
            if (this.attempt !== attempt || attempt.socket.readyState !== WS_OPEN) {
                return;
            }
            const now = Date.now();
            if (attempt.pingSentAt !== null) {
                if (now - attempt.pingSentAt >= this.heartbeatTimeoutMs) {
                    this.failAttempt(attempt, "WebSocket 心跳超时");
                }
                return;
            }
            if (now - attempt.lastRxAt >= this.heartbeatIntervalMs) {
                this.sendPing(attempt, now);
            }
        }, tickMs);
        this.unrefTimer(timer);
        this.heartbeatTimer = timer;
    }

    private probeHeartbeat(attempt: SocketAttempt): void {
        if (attempt.socket.readyState !== WS_OPEN || attempt.pingSentAt !== null) {
            return;
        }
        this.sendPing(attempt, Date.now());
    }

    private sendPing(attempt: SocketAttempt, now: number): void {
        try {
            attempt.socket.send(JSON.stringify({frame_type: "ping", ts: now}));
            attempt.pingSentAt = now;
        } catch {
            this.failAttempt(attempt, "WebSocket 心跳发送失败");
        }
    }

    private clearReconnectTimer(): void {
        if (this.reconnectTimer !== null) {
            clearTimeout(this.reconnectTimer);
            this.reconnectTimer = null;
        }
    }

    private clearConnectionTimers(): void {
        if (this.stableTimer !== null) {
            clearTimeout(this.stableTimer);
            this.stableTimer = null;
        }
        if (this.heartbeatTimer !== null) {
            clearInterval(this.heartbeatTimer);
            this.heartbeatTimer = null;
        }
    }

    private unrefTimer(timer: unknown): void {
        if (typeof timer === "object" && timer !== null && "unref" in timer) {
            (timer as { unref: () => void }).unref();
        }
    }

    private bindLifecycleEvents(): void {
        if (this.lifecycleBound || typeof window === "undefined" || typeof document === "undefined") {
            return;
        }
        this.networkOffline = typeof navigator !== "undefined" && navigator.onLine === false;
        window.addEventListener("offline", this.onNetworkOffline);
        window.addEventListener("online", this.onNetworkOnline);
        window.addEventListener("pageshow", this.onPageShow);
        document.addEventListener("visibilitychange", this.onVisibilityChange);
        this.lifecycleBound = true;
    }

    private unbindLifecycleEvents(): void {
        if (!this.lifecycleBound || typeof window === "undefined" || typeof document === "undefined") {
            return;
        }
        window.removeEventListener("offline", this.onNetworkOffline);
        window.removeEventListener("online", this.onNetworkOnline);
        window.removeEventListener("pageshow", this.onPageShow);
        document.removeEventListener("visibilitychange", this.onVisibilityChange);
        this.lifecycleBound = false;
    }

    private readonly onNetworkOffline = (): void => {
        this.networkOffline = true;
        this.clearReconnectTimer();
        if (!this.manualClosed && !this.attempt) {
            this.setConnectionState("offline");
        }
    };

    private readonly onNetworkOnline = (): void => {
        this.networkOffline = false;
        this.wakeUp();
    };

    private readonly onPageShow = (event: PageTransitionEvent): void => {
        if (event.persisted) {
            this.networkOffline = false;
            this.wakeUp();
        }
    };

    private readonly onVisibilityChange = (): void => {
        if (document.visibilityState === "visible") {
            this.wakeUp();
        }
    };

    private wakeUp(): void {
        if (this.manualClosed || this.nonRetryableClose) return;
        if (!this.attempt) {
            this.clearReconnectTimer();
            void this.connect().catch(() => undefined);
            return;
        }
        this.probeHeartbeat(this.attempt);
    }

    private setConnectionState(state: ChannelConnectionState): void {
        this.connectionState = state;
        this.emitConnectionState();
    }

    private emitConnectionState(): void {
        for (const listener of this.listeners) {
            listener(this.connectionState, this.reconnectAttempts);
        }
    }

    private closeQuietly(socket: WebSocket): void {
        try {
            socket.close();
        } catch {
            // ignore close failure
        }
    }

    private onMessage(event: MessageEvent): void {
        if (typeof event.data !== "string") return;

        let frame: Record<string, unknown>;
        try {
            frame = JSON.parse(event.data);
        } catch {
            return;
        }

        if (frame.frame_type === "pong") {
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
        const attempt = this.attempt;
        if (!attempt) {
            throw new Error("WebSocket 未连接");
        }
        if (attempt.socket.readyState === WS_OPEN) {
            try {
                attempt.socket.send(JSON.stringify(frame));
                return;
            } catch (error) {
                this.failAttempt(attempt, "WebSocket 发送失败");
                throw error;
            }
        }
        if (attempt.socket.readyState === WS_CONNECTING) {
            attempt.queue.push(frame);
            return;
        }
        throw new Error("WebSocket 未连接");
    }

    private flush(attempt: SocketAttempt): void {
        const frames = attempt.queue.splice(0);
        for (const frame of frames) {
            attempt.socket.send(JSON.stringify(frame));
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

function remoteErrorCode(body: unknown): string | undefined {
    if (body && typeof body === "object") {
        const record = body as Record<string, unknown>;
        const code = record.error_code ?? record.code;
        return typeof code === "string" ? code : undefined;
    }
    return undefined;
}

function errorMessage(frame: ChannelResponse): string {
    const body = frame.body;
    if (body && typeof body === "object") {
        const record = body as Record<string, unknown>;
        if ("error_message" in record) {
            return String(record.error_message);
        }
        if ("message" in record) {
            return String(record.message);
        }
    }
    return `通道请求失败: ${JSON.stringify(body)}`;
}

function nextRequestId(): string {
    if (typeof crypto !== "undefined" && "randomUUID" in crypto) {
        return crypto.randomUUID();
    }
    return `${Date.now()}-${Math.random().toString(16).slice(2)}`;
}
