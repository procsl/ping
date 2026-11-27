/**
 * transport 适配层（Q48-3）：把 WS 协议接进 assistant-ui 的 useExternalStoreRuntime。
 * 职责：消息内存仓库（Q44 只存内存）、WS 帧 → messages 更新、frame_id 去重（Q46）、
 * session 归属（Q54）、resume 恢复（Q45）、content（OpenAI 格式，Q59）↔ ThreadMessage 转换。
 * 所有业务流程在后端完成，本层只做搬运与渲染准备（Q40）。
 *
 * <p><b>不可变更新约定</b>：assistant-ui 的 ThreadMessageConverter 用 WeakMap 按消息对象
 * 引用缓存转换结果——任何流式增量都必须产生<b>新消息对象 + 新数组</b>，
 * 否则缓存命中旧值、打字机不渲染（原地修改会导致「生成完才显示」）。</p>
 */

import {wsChannel, type ServerFrame} from './wsChannel';
import {mediaUploader} from './mediaUploader';
import {fetchForward, fetchHistory} from '../hooks/useHistory';

/** 工具运行态（tool_start / tool_end 按 tool_call_id 关联，Q30 设计规范 4） */
export type ToolRun = {
    toolCallId: string;
    toolName: string;
    argsText: string;
    status: 'running' | 'done' | 'error';
    result?: string;
};

/** 媒体部件（content 里 image_url / audio_url part 的线上形态） */
export type MediaPart = {
    kind: 'image' | 'audio';
    url: string;      // 出站已是加密 token（Q36.1）
    name?: string;
};

/** 消耗（content JSON 附加 usage，2026-11-27 观测面板；字段可缺省——供应商不总给全） */
export type UsageInfo = {
    prompt_tokens?: number;
    completion_tokens?: number;
    total_tokens?: number;
    cached_tokens?: number;
    reasoning_tokens?: number;
};

/** 内部消息模型：后端消息与本地占位统一表示 */
export type AiMsg = {
    /** React key：有 orderId 用 orderId，本地占位用 l序号 */
    key: string;
    orderId?: number;
    role: 'user' | 'assistant';
    status: 'running' | 'complete' | 'incomplete';
    /** 文本内容（user 即正文；assistant 流式期间本地累加） */
    text: string;
    /** 思维链（reasoning_content 增量累加，2026-11-27 补充） */
    reasoning: string;
    /** user 消息的媒体 parts */
    media: MediaPart[];
    /** assistant 消息的工具调用（TOOL 结果消息归并至此） */
    toolCalls: ToolRun[];
    /** 消耗（观测面板；终态才有，2026-11-27） */
    usage?: UsageInfo;
    /** 原始响应 JSON（观测面板；content.response 字段） */
    response?: unknown;
    /** 本轮原始请求 JSON 字符串（观测面板；envelope.request_data） */
    requestData?: string;
    createDate?: string;
    /** 片段帧去重水位（≤ 水位丢弃，Q46/Q58①；reasoning 与 token 共用） */
    lastFrameId: number;
    /** 本地占位（尚未收到后端回执） */
    local: boolean;
};

/** 会话内错误（Q55：消息流内渲染，不出 toast） */
export type AiError = {
    code: string;
    message: string;
};

/** 模型向用户提问（ask 帧，2026-11-27 状态机）：等待用户作答 */
export type PendingAsk = {
    orderId?: number;
    toolCallId: string;
    question: string;
    /** 已回答文本（undefined = 等待中） */
    answered?: string;
};

export type TransportSnapshot = {
    sessionId: number | null;
    messages: AiMsg[];
    /** 本轮是否在生成或排队（assistant-ui isRunning） */
    running: boolean;
    /** 排队序号（Q20，null = 未排队） */
    queuePosition: number | null;
    errors: AiError[];
    /** 等待用户回答的提问（null = 无） */
    pendingAsk: PendingAsk | null;
    /** 已加载历史的最早游标（null = 未加载或还有更早） */
    earliestOrderId: number | null;
    hasMoreEarlier: boolean;
};

type Listener = () => void;

// ---------------------------------------------------------------------------
// content JSON（OpenAI 格式，Q59）解析
// ---------------------------------------------------------------------------

type ParsedContent = {
    text: string;
    reasoning: string;
    media: MediaPart[];
    toolCalls: ToolRun[];
    usage?: UsageInfo;
    response?: unknown;
};

/**
 * 解析入库 content（OpenAI 消息格式）。
 * user: content 字符串或 parts 数组（text / image_url / audio_url）；
 * assistant: content + 可选 tool_calls（Q59）；tool 结果由调用方归并。
 * 附加观测字段：usage / response（2026-11-27 观测面板）。
 */
export function parseContent(messageType: string, content: string): ParsedContent {
    const out: ParsedContent = {text: '', reasoning: '', media: [], toolCalls: []};
    let obj: unknown;
    try {
        obj = JSON.parse(content);
    } catch {
        out.text = content;            // 非 JSON 兜底当纯文本
        return out;
    }
    if (!obj || typeof obj !== 'object') {
        out.text = String(obj ?? '');
        return out;
    }
    const m = obj as Record<string, unknown>;

    if (messageType === 'TOOL') {
        out.text = typeof m.content === 'string' ? m.content : JSON.stringify(m.content ?? '');
        return out;
    }

    const c = m.content;
    if (typeof c === 'string') {
        out.text = c;
    } else if (Array.isArray(c)) {
        for (const part of c) {
            if (!part || typeof part !== 'object') continue;
            const p = part as Record<string, unknown>;
            if (p.type === 'text' && typeof p.text === 'string') {
                out.text += (out.text ? '\n' : '') + p.text;
            } else if (p.type === 'image_url') {
                const url = (p.image_url as { url?: string } | undefined)?.url;
                if (url) out.media.push({kind: 'image', url, name: p.name as string | undefined});
            } else if (p.type === 'audio_url') {
                const url = (p.audio_url as { url?: string } | undefined)?.url;
                if (url) out.media.push({kind: 'audio', url, name: p.name as string | undefined});
            }
        }
    }

    const calls = m.tool_calls;
    if (Array.isArray(calls)) {
        for (const call of calls) {
            if (!call || typeof call !== 'object') continue;
            const ca = call as Record<string, unknown>;
            const fn = ca.function as Record<string, unknown> | undefined;
            out.toolCalls.push({
                toolCallId: String(ca.id ?? ''),
                toolName: String(fn?.name ?? 'tool'),
                argsText: String(fn?.arguments ?? ''),
                status: 'running',
            });
        }
    }

    // 思维链（content JSON 附加字段，2026-11-27 补充）
    if (typeof m.reasoning_content === 'string') {
        out.reasoning = m.reasoning_content;
    }
    // 观测面板（2026-11-27）：消耗与原始响应
    if (m.usage && typeof m.usage === 'object') {
        out.usage = m.usage as UsageInfo;
    }
    if (m.response !== undefined) {
        out.response = m.response;
    }
    return out;
}

/** content 的 status 字段（assistant 唯一附加字段，Q59 决定 1） */
export function parseStatus(content: string): 'running' | 'complete' | 'incomplete' {
    try {
        const obj = JSON.parse(content) as { status?: string };
        if (obj?.status === 'running' || obj?.status === 'incomplete') return obj.status;
    } catch { /* 忽略 */ }
    return 'complete';
}

// ---------------------------------------------------------------------------
// transport 单例
// ---------------------------------------------------------------------------

let localSeq = 0;

class AiTransport {
    private sessionId: number | null = null;
    private messages: AiMsg[] = [];
    private queuePosition: number | null = null;
    private errors: AiError[] = [];
    private pendingAsk: PendingAsk | null = null;
    private runningFlag = false;
    private earliestOrderId: number | null = null;
    private hasMoreEarlier = false;
    private loading = false;

    private snapshot: TransportSnapshot = this.build();
    private listeners = new Set<Listener>();

    /** App 注入：草稿首条消息发送时创建会话（Q51.1），创建后回填 id */
    ensureSession: (() => Promise<number>) | null = null;

    constructor() {
        wsChannel.onFrame(frame => this.onFrame(frame));
    }

    // ---- React 订阅（useSyncExternalStore） ----

    subscribe = (listener: Listener): (() => void) => {
        this.listeners.add(listener);
        return () => this.listeners.delete(listener);
    };

    getSnapshot = (): TransportSnapshot => this.snapshot;

    /** 调试钩子：帧/发布计数（无头浏览器取证用），无 window 环境自动跳过 */
    private dbg(event: string, detail?: string): void {
        if (typeof window === 'undefined') return;
        const w = window as unknown as { __aiDebug?: Record<string, unknown> };
        w.__aiDebug = w.__aiDebug ?? {frames: 0, publishes: 0, events: [] as string[]};
        const d = w.__aiDebug;
        if (event === 'frame') d.frames = (d.frames as number) + 1;
        if (event === 'publish') d.publishes = (d.publishes as number) + 1;
        const last = [...this.messages].reverse().find(m => m.role === 'assistant');
        (d.events as string[]).push(
            `${event}${detail ? ':' + detail : ''} msgs=${this.messages.length} `
            + `asstLen=${last?.text.length ?? 0} asstKey=${last?.key ?? '-'} status=${last?.status ?? '-'}`);
        if ((d.events as string[]).length > 80) (d.events as string[]).shift();
        d.lastSnapshot = this.snapshot;
    }

    // ---- 会话切换 / 历史加载（Q58③） ----

    /** 切换会话：清空内存、backward 拉 50 条（Q59 决定 5），发现 running 则 resume */
    async loadHistory(sessionId: number): Promise<void> {
        this.sessionId = sessionId;
        this.messages = [];
        this.queuePosition = null;
        this.errors = [];
        this.pendingAsk = null;
        this.runningFlag = false;
        this.earliestOrderId = null;
        this.hasMoreEarlier = false;
        this.publish();

        const items = await fetchHistory({sessionId, direction: 'backward', limit: 50});
        if (this.sessionId !== sessionId) return;   // 加载期间已切换会话
        this.mergeHistory(items, 'backward');

        // 最新消息仍 running → 渲染占位并发 resume（流程图 3，约定 10）
        const last = [...this.messages].reverse().find(m => m.role === 'assistant');
        if (last?.status === 'running' && last.orderId != null) {
            this.runningFlag = true;
            this.publish();
            wsChannel.send({type: 'resume', session_id: sessionId, order_id: last.orderId});
        }
    }

    /** 滚动到顶再拉更早（Q58③ loadEarlier 模式） */
    async loadEarlier(): Promise<void> {
        const sid = this.sessionId;
        if (sid == null || this.loading || !this.hasMoreEarlier || this.earliestOrderId == null) return;
        this.loading = true;
        try {
            const items = await fetchHistory({
                sessionId: sid, cursorId: this.earliestOrderId, direction: 'backward', limit: 50,
            });
            if (this.sessionId !== sid) return;
            this.mergeHistory(items, 'backward');
        } finally {
            this.loading = false;
        }
    }

    /** resumed-by-api：forward 拉终态替换（Q45） */
    private async fetchTerminal(sessionId: number, orderId: number): Promise<void> {
        const items = await fetchForward({sessionId, cursorId: orderId, limit: 50});
        if (this.sessionId !== sessionId) return;
        this.mergeHistory(items, 'forward');
        this.runningFlag = this.messages.some(m => m.status === 'running');
        this.publish();
    }

    /**
     * 合并历史/终态消息（恒按 order_id 升序，Q15）。
     * TOOL 消息归并进含对应 tool_call_id 的 assistant（Q52：工具折叠进助手卡片）。
     */
    private mergeHistory(
        items: Array<{
            order_id: number; message_type: string; status: string; content: string;
            create_date?: string; request_data?: string;
        }>,
        direction: 'backward' | 'forward',
    ): void {
        const toolItems = items.filter(i => i.message_type === 'TOOL');
        const normal = items.filter(i => i.message_type !== 'TOOL');

        const next = [...this.messages];
        for (const item of normal) {
            const parsed = parseContent(item.message_type, item.content);
            const msg: AiMsg = {
                key: `m-${item.order_id}`,
                orderId: item.order_id,
                role: item.message_type === 'USER' ? 'user' : 'assistant',
                status: item.message_type === 'USER'
                    ? 'complete'
                    : (item.status as AiMsg['status']) || 'complete',
                text: parsed.text,
                reasoning: parsed.reasoning,
                media: parsed.media,
                toolCalls: parsed.toolCalls,
                usage: parsed.usage,
                response: parsed.response,
                requestData: item.request_data,
                createDate: item.create_date,
                // 历史里的 running 消息（断线场景）要接收 resume 回放的片段帧（约定 10）
                lastFrameId: item.status === 'running' ? -1 : Number.MAX_SAFE_INTEGER,
                local: false,
            };
            const idx = next.findIndex(m => m.orderId === item.order_id);
            if (idx >= 0) {
                next[idx] = msg;                        // forward 整条覆盖（权威数据在服务端，Q44）
            } else {
                next.push(msg);
            }
        }
        this.messages = next;

        // TOOL 归并（内部不可变 patch）
        for (const tool of toolItems) {
            this.mergeToolResult(tool.order_id, tool.content);
        }

        this.messages = [...this.messages].sort((a, b) =>
            (a.orderId ?? Number.MAX_SAFE_INTEGER) - (b.orderId ?? Number.MAX_SAFE_INTEGER));

        if (direction === 'backward' && normal.length > 0) {
            this.earliestOrderId = Math.min(...normal.map(n => n.order_id));
            this.hasMoreEarlier = normal.length >= 50;
        }
        this.publish();
    }

    /** 工具结果归并：按 tool_call_id 找最近一条 assistant 回填（Q30 设计规范 4） */
    private mergeToolResult(orderId: number, content: string): void {
        const parsed = parseContent('TOOL', content);
        let toolCallId = '';
        try {
            toolCallId = String((JSON.parse(content) as { tool_call_id?: string }).tool_call_id ?? '');
        } catch { /* 忽略 */ }
        if (!toolCallId) return;

        const targetIdx = [...this.messages]
            .map((m, i) => ({m, i}))
            .filter(({m}) => m.role === 'assistant' && (m.orderId ?? Infinity) < orderId)
            .reverse()
            .find(({m}) => m.toolCalls.some(t => t.toolCallId === toolCallId))?.i;
        if (targetIdx === undefined) return;

        const target = this.messages[targetIdx];
        const arr = [...this.messages];
        arr[targetIdx] = {
            ...target,
            toolCalls: target.toolCalls.map(t => t.toolCallId === toolCallId
                ? {...t, status: 'done' as const, result: parsed.text} : t),
        };
        this.messages = arr;
    }

    // ---- 发送（Q58② 发送流） ----

    /**
     * Composer onNew → 草稿先确保会话 → 检查上传 → 发 chat → 本地插占位。
     * media 从 mediaUploader 单例取（选完已上传，Q53）。
     */
    async submit(text: string): Promise<void> {
        const content = text.trim();
        if (!content) return;

        // 草稿会话：首条消息发送时才 POST 会话拿 id（Q51.1）
        if (this.sessionId == null) {
            if (!this.ensureSession) throw new Error('会话未就绪');
            this.sessionId = await this.ensureSession();
        }
        const sessionId = this.sessionId;

        // 有待答提问时直接发新消息 = 放弃提问（先答"跳过"保持状态机一致）
        if (this.pendingAsk && this.pendingAsk.answered == null) {
            this.answer('用户跳过了该问题，直接发起了新消息');
        }

        // 媒体必须是完整 token 才可发送（Q53）
        if (mediaUploader.hasPending() || mediaUploader.hasError()) {
            throw new Error('媒体尚未上传完成，请等待或重试');
        }
        const media = mediaUploader.toMediaRefs();

        const sent = wsChannel.send({
            type: 'chat',
            session_id: sessionId,
            content,
            media: media.length > 0 ? media : undefined,
        });
        if (!sent) throw new Error('连接已断开，请稍后重试');

        // 本地占位：用户消息 + 助手 running 占位（等回执/首帧绑定）
        this.messages = [...this.messages,
            {
                key: `m-l${++localSeq}`,
                role: 'user',
                status: 'complete',
                text: content,
                reasoning: '',
                media: media.map(m => ({kind: m.type, url: m.url, name: m.name})),
                toolCalls: [],
                lastFrameId: Number.MAX_SAFE_INTEGER,
                local: true,
            },
            {
                key: `m-l${++localSeq}`,
                role: 'assistant',
                status: 'running',
                text: '',
                reasoning: '',
                media: [],
                toolCalls: [],
                lastFrameId: -1,                // 等首帧绑定 orderId 后从 0 开始去重
                local: true,
            }];
        this.errors = [];
        this.runningFlag = true;
        this.publish();
        mediaUploader.clear();               // 发出即清空（Q53）
    }

    /** 停止：生成中 = WS stop；排队中 = 移出队列（约定 12，都发 stop） */
    stop(): void {
        if (this.sessionId == null) return;
        wsChannel.send({type: 'stop', session_id: this.sessionId});
    }

    /** 复位（切换会话由 loadHistory 负责；此处供 App 卸载与新建草稿用） */
    reset(): void {
        this.sessionId = null;
        this.messages = [];
        this.errors = [];
        this.pendingAsk = null;
        this.queuePosition = null;
        this.runningFlag = false;
        this.earliestOrderId = null;
        this.hasMoreEarlier = false;
        this.publish();
    }

    clearErrors(): void {
        this.errors = [];
        this.publish();
    }

    /** 本地发送失败等前端错误，同样进消息流展示（Q55 不出 toast） */
    pushError(code: string, message: string): void {
        this.errors = [...this.errors, {code, message}];
        this.publish();
    }

    // ---- WS 帧处理（Q58① 渲染流） ----

    private onFrame(frame: ServerFrame): void {
        this.dbg('frame', frame.type);
        // session 归属：帧按 session_id 归属当前页面会话，其余丢弃（Q54/Q58①）
        if (frame.session_id != null && this.sessionId != null
            && frame.session_id !== this.sessionId) {
            this.dbg('drop-session', `frame=${frame.session_id} cur=${this.sessionId}`);
            return;
        }

        switch (frame.type) {
            case 'token':
                this.onToken(frame);
                break;
            case 'reasoning':
                this.onReasoning(frame);
                break;
            case 'tool_start':
                this.onToolStart(frame);
                break;
            case 'tool_end':
                this.onToolEnd(frame);
                break;
            case 'message':
                this.onTerminalMessage(frame);
                break;
            case 'ask':
                this.onAsk(frame);
                break;
            case 'done':
                this.onDone();
                break;
            case 'error':
                this.onError(frame);
                break;
            case 'queued':
                this.queuePosition = frame.position ?? 1;
                this.publish();
                break;
            case 'resumed-by-api':
                if (frame.session_id != null && frame.order_id != null) {
                    void this.fetchTerminal(frame.session_id, frame.order_id);
                }
                break;
            case 'pong':
            default:
                break;                       // 心跳与未知帧忽略
        }
    }

    /**
     * 片段帧统一入口：定位 assistant（无则把本地 running 占位绑定给它，Q58②）、
     * frame_id 去重（≤ 水位丢，Q46）、应用不可变 patch。
     * 返回是否已写入（true 时调用方负责 publish）。
     */
    private patchStreaming(
        orderId: number,
        frameId: number | undefined,
        patch: (m: AiMsg) => AiMsg,
    ): boolean {
        let idx = this.messages.findIndex(m => m.orderId === orderId);
        let base: AiMsg;
        if (idx >= 0) {
            base = this.messages[idx];
        } else {
            // 绑定本地 running 占位（无 orderId）或新建
            idx = this.messages.findIndex(m => m.local && m.role === 'assistant'
                && m.status === 'running' && m.orderId == null);
            if (idx >= 0) {
                base = {
                    ...this.messages[idx],
                    orderId,
                    key: `m-${orderId}`,
                    local: false,
                    lastFrameId: -1,
                };
            } else {
                base = {
                    key: `m-${orderId}`,
                    orderId,
                    role: 'assistant',
                    status: 'running',
                    text: '',
                    reasoning: '',
                    media: [],
                    toolCalls: [],
                    lastFrameId: -1,
                    local: false,
                };
                this.messages = [...this.messages, base];
                idx = this.messages.length - 1;
            }
        }

        if (base.status !== 'running') return false;   // 终态消息不收片段帧
        const fid = frameId ?? 0;
        if (fid <= base.lastFrameId) return false;     // ≤ 水位丢（Q46/Q58①）

        const arr = [...this.messages];
        arr[idx] = patch({...base, lastFrameId: fid});
        this.messages = arr;
        return true;
    }

    private onToken(frame: ServerFrame): void {
        if (frame.order_id == null) return;
        const delta = frame.text ?? '';
        if (!delta) return;
        const written = this.patchStreaming(frame.order_id, frame.frame_id,
            m => ({...m, text: m.text + delta}));
        this.dbg(written ? 'token-ok' : 'token-skip', `f${frame.frame_id}`);
        if (written) {
            this.runningFlag = true;
            this.publish();
        }
    }

    /** 思维链增量（与 token 共用 frame_id 水位，后端同一 frameSeq） */
    private onReasoning(frame: ServerFrame): void {
        if (frame.order_id == null) return;
        const delta = frame.text ?? '';
        if (!delta) return;
        const written = this.patchStreaming(frame.order_id, frame.frame_id,
            m => ({...m, reasoning: m.reasoning + delta}));
        this.dbg(written ? 'reasoning-ok' : 'reasoning-skip', `f${frame.frame_id}`);
        if (written) {
            this.runningFlag = true;
            this.publish();
        }
    }

    private onToolStart(frame: ServerFrame): void {
        if (frame.order_id == null || !frame.tool_call_id) return;
        const callId = frame.tool_call_id;
        const toolName = frame.tool_name ?? 'tool';
        const argsText = frame.args ?? '';
        const written = this.patchStreaming(frame.order_id, frame.frame_id, m =>
            m.toolCalls.some(t => t.toolCallId === callId) ? m : {
                ...m,
                toolCalls: [...m.toolCalls, {
                    toolCallId: callId, toolName, argsText, status: 'running' as const,
                }],
            });
        if (written) this.publish();
    }

    private onToolEnd(frame: ServerFrame): void {
        if (frame.order_id == null || !frame.tool_call_id) return;
        const callId = frame.tool_call_id;
        const success = frame.success ?? false;
        const result = frame.result;
        const written = this.patchStreaming(frame.order_id, frame.frame_id, m => ({
            ...m,
            toolCalls: m.toolCalls.map(t => t.toolCallId === callId
                ? {...t, status: success ? ('done' as const) : ('error' as const), result} : t),
        }));
        if (written) this.publish();
    }

    /** ask 帧：模型提问，渲染提问卡片等待用户作答（状态机 WAITING_ANSWER） */
    private onAsk(frame: ServerFrame): void {
        if (frame.order_id == null || !frame.tool_call_id || !frame.question) return;
        this.pendingAsk = {
            orderId: frame.order_id,
            toolCallId: frame.tool_call_id,
            question: frame.question,
        };
        this.publish();
    }

    /**
     * 回答提问（AskCard 提交）：发 answer 帧，本地标记已答
     * （模型经状态机 Answer 事件继续生成）
     */
    answer(text: string): void {
        if (!this.pendingAsk || this.sessionId == null) return;
        const sent = wsChannel.send({
            type: 'answer',
            session_id: this.sessionId,
            tool_call_id: this.pendingAsk.toolCallId,
            text,
        });
        if (!sent) {
            this.pushError('SEND_FAILED', '连接已断开，请稍后重试');
            return;
        }
        this.pendingAsk = {...this.pendingAsk, answered: text.trim() || '（跳过）'};
        this.publish();
    }

    /** 终态 message：整条替换（设计规范 1：终态以 message 事件为准） */
    private onTerminalMessage(frame: ServerFrame): void {
        const raw = frame.message;
        if (!raw || typeof raw === 'string' || raw.order_id == null) return;
        const env = raw;

        // TOOL 结果消息：归并进 assistant，不单独成条（Q52）
        if (env.message_type === 'TOOL') {
            this.mergeToolResult(env.order_id, env.content);
            this.publish();
            return;
        }

        const parsed = parseContent(env.message_type, env.content);
        const role: AiMsg['role'] = env.message_type === 'USER' ? 'user' : 'assistant';
        // status=running 的 message 帧是「占位通知」（后端 insertRunningRow 后即推），
        // 不是终态——必须保留片段帧接收水位（-1），否则 frame_id 去重会丢掉全部 token
        const isRunningNotice = role === 'assistant' && env.status === 'running';
        const msg: AiMsg = {
            key: `m-${env.order_id}`,
            orderId: env.order_id,
            role,
            status: role === 'user' ? 'complete' : (env.status as AiMsg['status']) || 'complete',
            text: parsed.text,
            reasoning: parsed.reasoning,
            media: parsed.media,
            toolCalls: parsed.toolCalls,
            usage: parsed.usage,
            response: parsed.response,
            requestData: env.request_data,
            createDate: env.create_date,
            lastFrameId: isRunningNotice ? -1 : Number.MAX_SAFE_INTEGER,
            local: false,
        };

        const arr = [...this.messages];
        const idx = arr.findIndex(m => m.orderId === env.order_id);
        if (idx >= 0) {
            arr[idx] = msg;
        } else if (role === 'user') {
            // 用户回执：吸收本地占位（无 orderId 的 user 占位）
            const ph = arr.findIndex(m => m.local && m.role === 'user' && m.orderId == null);
            if (ph >= 0) {
                arr[ph] = {...msg, key: arr[ph].key};
            } else {
                arr.push(msg);
            }
        } else {
            // 助手终态：吸收 running 占位或插入
            const ph = arr.findIndex(m => m.local && m.role === 'assistant'
                && m.status === 'running' && m.orderId == null);
            if (ph >= 0) {
                arr[ph] = {...msg, key: arr[ph].key};
            } else {
                arr.push(msg);
            }
        }
        arr.sort((a, b) => this.orderOf(a) - this.orderOf(b));
        this.messages = arr;
        this.publish();
    }

    private orderOf(m: AiMsg): number {
        if (m.orderId != null) return m.orderId;
        // 本地占位排在末尾（其后端 order 尚未知）
        return Number.MAX_SAFE_INTEGER - (m.role === 'user' ? 2 : 1);
    }

    private onDone(): void {
        // 兜底：终态 message 应先到；仍 running 的标 incomplete（断线/异常，设计规范 3）
        this.messages = this.messages.map(m => m.status === 'running'
            ? {...m, status: 'incomplete' as const} : m);
        this.queuePosition = null;
        this.runningFlag = false;
        this.publish();
    }

    private onError(frame: ServerFrame): void {
        this.errors = [...this.errors, {
            code: frame.code ?? 'ERROR',
            message: typeof frame.message === 'string' ? frame.message : '发生错误',
        }];
        // error → 本轮 incomplete（Q30 映射）
        this.messages = this.messages.map(m => m.status === 'running'
            ? {...m, status: 'incomplete' as const} : m);
        this.queuePosition = null;
        this.runningFlag = false;
        this.publish();
    }

    private build(): TransportSnapshot {
        return {
            sessionId: this.sessionId,
            messages: this.messages,
            running: this.runningFlag || this.queuePosition != null,
            queuePosition: this.queuePosition,
            errors: this.errors,
            pendingAsk: this.pendingAsk,
            earliestOrderId: this.earliestOrderId,
            hasMoreEarlier: this.hasMoreEarlier,
        };
    }

    private publish(): void {
        this.snapshot = this.build();
        this.dbg('publish');
        for (const l of this.listeners) l();
    }
}

/** 页面级单例：前端数据只存内存、不持久化（Q44） */
export const aiTransport = new AiTransport();
