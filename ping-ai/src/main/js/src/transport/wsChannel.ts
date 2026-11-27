/**
 * WS 通道（Q50：端点 /ai/channel；约定 2：心跳 30s；Q54：退避重连 1→30s）。
 * 页面加载即连接；同一页面多会话共用这一条（帧按 session_id 归属，Q54）。
 * 本层只管连接生命周期与帧收发，业务语义在 aiTransport。
 */

/** 后端 → 前端帧（9 种 + pong），字段 SNAKE_CASE */
export type ServerFrame = {
    type: string;
    session_id?: number;
    order_id?: number;
    frame_id?: number;
    // message（终态信封）或 error（字符串文案），按 type 区分
    message?: string | {
        order_id: number;
        message_type: string;
        status: string;
        content: string;
        create_date?: string;
        /** 本轮原始请求 JSON（观测面板，2026-11-27，仅 ASSISTANT 终态带） */
        request_data?: string;
    };
    // ask（ask_user 提问，2026-11-27）
    question?: string;
    // token
    text?: string;
    // tool_start / tool_end
    tool_name?: string;
    tool_call_id?: string;
    args?: string;
    result?: string;
    success?: boolean;
    // done
    stop_reason?: string;
    // error
    code?: string;
    // queued
    position?: number;
    // resumed-by-api 用 message 里的 order_id
};

/** 前端 → 后端帧（5 种） */
export type ClientFrame =
    | { type: 'chat'; session_id: number; content: string; media?: MediaRef[] }
    | { type: 'answer'; session_id: number; tool_call_id: string; text: string }
    | { type: 'stop'; session_id: number }
    | { type: 'ping' }
    | { type: 'resume'; session_id: number; order_id: number };

/** 线上媒体引用（Q36 线上格式） */
export type MediaRef = {
    type: 'image' | 'audio';
    mime_type: string;
    url: string;
    name: string;
};

export type ChannelStatus = 'connecting' | 'open' | 'closed';

type FrameListener = (frame: ServerFrame) => void;
type StatusListener = (status: ChannelStatus) => void;

const HEARTBEAT_MS = 30_000;          // 心跳：前端每 30s 发 ping（约定 2）
const BACKOFF_BASE_MS = 1_000;        // 指数退避 1s 起（Q54）
const BACKOFF_MAX_MS = 30_000;        // 上限 30s（Q54）

export class WsChannel {
    private ws: WebSocket | null = null;
    private frameListeners = new Set<FrameListener>();
    private statusListeners = new Set<StatusListener>();
    private heartbeatTimer: number | null = null;
    private reconnectTimer: number | null = null;
    private retryDelay = BACKOFF_BASE_MS;
    private status: ChannelStatus = 'closed';

    /** 建立连接（幂等，已连接则忽略） */
    connect(): void {
        if (this.ws && (this.ws.readyState === WebSocket.OPEN
            || this.ws.readyState === WebSocket.CONNECTING)) {
            return;
        }
        this.setStatus('connecting');
        const proto = location.protocol === 'https:' ? 'wss' : 'ws';
        const ws = new WebSocket(`${proto}://${location.host}/ai/channel`);
        this.ws = ws;

        ws.onopen = () => {
            this.retryDelay = BACKOFF_BASE_MS;   // 成功即重置（Q54）
            this.setStatus('open');
            this.startHeartbeat();
        };
        ws.onmessage = (ev) => {
            let frame: ServerFrame;
            try {
                frame = JSON.parse(ev.data as string);
            } catch {
                return;                          // 非法帧丢弃
            }
            for (const l of this.frameListeners) l(frame);
        };
        ws.onclose = () => {
            this.stopHeartbeat();
            this.setStatus('closed');
            this.scheduleReconnect();
        };
        ws.onerror = () => {
            // onclose 必然随后触发，重连由 onclose 统一驱动
        };
    }

    /** 发送一帧（未连接时静默丢弃——重连后的恢复由上层 resume 兜底，Q45） */
    send(frame: ClientFrame): boolean {
        if (!this.ws || this.ws.readyState !== WebSocket.OPEN) return false;
        this.ws.send(JSON.stringify(frame));
        return true;
    }

    onFrame(listener: FrameListener): () => void {
        this.frameListeners.add(listener);
        return () => this.frameListeners.delete(listener);
    }

    onStatus(listener: StatusListener): () => void {
        this.statusListeners.add(listener);
        listener(this.status);                   // 立即同步当前状态
        return () => this.statusListeners.delete(listener);
    }

    getStatus(): ChannelStatus {
        return this.status;
    }

    private setStatus(status: ChannelStatus): void {
        this.status = status;
        for (const l of this.statusListeners) l(status);
    }

    private startHeartbeat(): void {
        this.stopHeartbeat();
        this.heartbeatTimer = window.setInterval(() => {
            this.send({type: 'ping'});
        }, HEARTBEAT_MS);
    }

    private stopHeartbeat(): void {
        if (this.heartbeatTimer !== null) {
            window.clearInterval(this.heartbeatTimer);
            this.heartbeatTimer = null;
        }
    }

    /** 指数退避重连 1s → 2s → … → 30s（Q54） */
    private scheduleReconnect(): void {
        if (this.reconnectTimer !== null) return;
        const delay = this.retryDelay;
        this.retryDelay = Math.min(this.retryDelay * 2, BACKOFF_MAX_MS);
        this.reconnectTimer = window.setTimeout(() => {
            this.reconnectTimer = null;
            this.connect();
        }, delay);
    }
}

/** 页面级单例：每标签页一条独立 WS（Q54） */
export const wsChannel = new WsChannel();
