import type {Channel} from "./channel";
import {projectTimelineEvents, withLiveBubble} from "./history";
import {parsePendingApproval, parseTimelineEvent} from "./protocol";
import {sessionPath} from "./session-state";
import type {SessionApi} from "./session-api";
import type {
    ChatMessage,
    CommandBody,
    FileAttachment,
    InboxItem,
    PendingApproval,
    RuntimeSessionSnapshot,
    SessionPage,
    SessionSnapshot,
    SessionView,
    WireTimelineEvent,
} from "./types";

export interface SessionManagerOptions {
    api: SessionApi;
    channel: Channel;
    pollIntervalMs?: number;
    reconnectIntervalMs?: number;
    recoveryTimeoutMs?: number;
    ownsChannel?: boolean;
    idGenerator?: () => string;
    now?: () => Date;
}

export class SessionManager {

    private readonly api: SessionApi;
    private readonly channel: Channel;
    private readonly reconnectIntervalMs: number;
    private readonly ownsChannel: boolean;
    private readonly now: () => Date;

    private persistedEvents: WireTimelineEvent[] = [];
    private readonly seenEventKeys = new Set<string>();
    private lastCursor: string | null = null;
    private inbox: InboxItem[] = [];
    private pendingApproval: PendingApproval | null = null;
    private live: {turnId: string; text: string; reasoning: string} | null = null;
    private messagesCache: ChatMessage[] = [];

    private loading = false;
    private running = false;
    private reconnecting = false;
    private readonly canResume = false;
    private activeRunId: string | null = null;
    private channelState: SessionSnapshot["channelState"] = "connecting";
    private reconnectAttempt = 0;
    private error: string | null = null;
    private currentSessionId: string | null = null;
    private generation = 0;
    private closed = false;
    private retryTimer: ReturnType<typeof setTimeout> | null = null;
    private activeIterator: AsyncIterator<unknown> | null = null;
    private streamingSessionId: string | null = null;
    private inflightSessionId: string | null = null;
    private inflightLoad: Promise<void> | null = null;
    private unsubscribeConnection: (() => void) | null = null;

    private snapshot: SessionSnapshot;
    private readonly listeners = new Set<() => void>();

    constructor(options: SessionManagerOptions) {
        this.api = options.api;
        this.channel = options.channel;
        this.reconnectIntervalMs = options.reconnectIntervalMs ?? 1000;
        this.ownsChannel = options.ownsChannel ?? true;
        this.now = options.now ?? (() => new Date());
        this.snapshot = this.build();
        this.unsubscribeConnection = this.channel.onConnectionChange?.((state, attempt) => {
            if (this.closed) return;
            this.channelState = state;
            this.reconnectAttempt = attempt;
            this.emit();
        }) ?? null;
    }

    subscribe = (listener: () => void): (() => void) => {
        this.listeners.add(listener);
        return () => this.listeners.delete(listener);
    };

    getSnapshot = (): SessionSnapshot => this.snapshot;

    findSessions(offset = 1, limit = 50): Promise<SessionPage> {
        return this.api.findSessions(offset, limit);
    }

    findSession(sessionId: string): Promise<SessionView> {
        return this.api.findSession(sessionId);
    }

    deleteSession(sessionId: string): Promise<void> {
        if (sessionId === this.currentSessionId) this.clearSession();
        return this.api.deleteSession(sessionId);
    }

    async loadSession(sessionId: string): Promise<void> {
        if (this.currentSessionId === sessionId && this.streamingSessionId === sessionId) {
            return;
        }
        if (this.inflightLoad && this.inflightSessionId === sessionId) {
            return this.inflightLoad;
        }
        const promise = this.doLoadSession(sessionId).finally(() => {
            if (this.inflightLoad === promise) {
                this.inflightLoad = null;
                this.inflightSessionId = null;
            }
        });
        this.inflightSessionId = sessionId;
        this.inflightLoad = promise;
        return promise;
    }

    private async doLoadSession(sessionId: string): Promise<void> {
        const generation = this.reset(sessionId);
        this.loading = true;
        this.emit();
        try {
            await this.syncFromServer(sessionId, generation);
        } catch (error) {
            if (this.isCurrent(sessionId, generation)) {
                this.loading = false;
                this.error = errorMessage(error);
                this.emit();
            }
            throw error;
        }
        if (this.isCurrent(sessionId, generation)) {
            this.loading = false;
            this.emit();
            void this.runEventStream(sessionId, generation);
        }
    }

    private async ensureSessionStreaming(sessionId: string): Promise<void> {
        this.closed = false;
        if (this.currentSessionId === sessionId && this.streamingSessionId === sessionId) {
            return;
        }
        await this.loadSession(sessionId);
        if (this.currentSessionId !== sessionId || this.streamingSessionId !== sessionId) {
            await this.doLoadSession(sessionId);
        }
    }

    clearSession(): void {
        this.reset(null);
        this.emit();
    }

    async chat(sessionId: string, text: string, fileIds: string[] = [],
               _attachments: FileAttachment[] = [], _modelFileIds?: string[]): Promise<void> {
        const clean = text ?? "";
        if (!clean.trim() && fileIds.length === 0) {
            throw new Error("消息内容和附件不能同时为空");
        }
        await this.ensureSessionStreaming(sessionId);
        await this.submitCommand({
            type: "message",
            text: clean,
            file_ids: fileIds,
            delivery: "AUTO",
        });
    }

    async queueOrSteer(sessionId: string, text: string, fileIds: string[] = [],
                       _modelFileIds?: string[], mode: "queue" | "steer" = "queue",
                       _first = false): Promise<void> {
        await this.ensureSessionStreaming(sessionId);
        await this.submitCommand({
            type: "message",
            text,
            file_ids: fileIds,
            delivery: mode === "steer" ? "STEER" : "QUEUE",
        });
    }

    async decide(choices: Record<string, boolean>, message = ""): Promise<void> {
        const sessionId = this.currentSessionId;
        const approval = this.pendingApproval;
        if (!sessionId || !approval) return;
        const decisions = approval.toolCalls.map(call => {
            const approved = call.awaitingDecision ? (choices[call.key] ?? true) : true;
            return {
                tool_call_id: call.key,
                approved,
                message: call.awaitingDecision && !approved ? message : "",
            };
        });
        await this.submitCommand({
            type: "approval",
            question_id: approval.questionId,
            decisions,
        });
    }

    async cancel(): Promise<void> {
        const sessionId = this.currentSessionId;
        if (!sessionId) return;
        await this.submitCommand({type: "cancel", reason: "用户取消"});
    }

    async inboxAction(itemId: string,
                      action: "remove" | "undo" | "reorder" | "to_queue" | "steer_now"): Promise<InboxItem | undefined> {
        const sessionId = this.currentSessionId;
        if (!sessionId) return undefined;
        if (action !== "remove" && action !== "undo") return undefined;
        const item = this.inbox.find(entry => entry.id === itemId);
        await this.submitCommand({type: "cancel", target_item_id: itemId, reason: "移除队列项"});
        return action === "undo" ? item : undefined;
    }

    async branchFromMessage(messageId: string): Promise<SessionView> {
        const sessionId = this.currentSessionId;
        if (!sessionId) throw new Error("当前没有会话");
        const index = this.userMessageIndex(messageId);
        if (index < 0) throw new Error("只能从用户消息创建分支会话");
        const branch = await this.api.createSession({
            sourceSessionId: sessionId,
            userMessageIndex: index,
        });
        await this.loadSession(branch.id);
        return branch;
    }

    async rewindToMessage(messageId: string): Promise<void> {
        await this.branchFromMessage(messageId);
    }

    async retryConnection(): Promise<void> {
        try {
            await this.channel.open();
            this.channelState = "connected";
            this.error = null;
            if (this.reconnecting && this.currentSessionId) {
                const generation = this.generation;
                const sessionId = this.currentSessionId;
                this.stopEventStream();
                await this.recoverSession(sessionId, generation);
            }
        } catch (error) {
            if (!this.closed) this.error = errorMessage(error);
        }
        this.emit();
    }

    async resumeRun(): Promise<void> {
        const sessionId = this.currentSessionId;
        if (!sessionId || this.closed) return;
        const generation = this.generation;
        this.stopEventStream();
        await this.recoverSession(sessionId, generation);
    }

    close(): void {
        this.closed = true;
        this.generation++;
        this.stopTimers();
        this.stopEventStream();
        this.unsubscribeConnection?.();
        this.unsubscribeConnection = null;
        if (this.ownsChannel) this.channel.close();
    }

    clearError(): void {
        this.error = null;
        this.emit();
    }

    private async submitCommand(command: CommandBody): Promise<void> {
        const sessionId = this.currentSessionId;
        if (!sessionId) throw new Error("当前没有会话");
        if (this.closed) this.closed = false;
        try {
            await this.api.submit(sessionId, command);
            this.error = null;
            this.emit();
        } catch (error) {
            this.error = errorMessage(error);
            this.emit();
            throw error;
        }
    }

    private async syncFromServer(sessionId: string, generation: number): Promise<void> {
        const snapshot = await this.api.snapshot(sessionId);
        const events: WireTimelineEvent[] = [];
        let cursor: string | null = null;
        let lastPageCursor: string | null = null;
        for (let pageNo = 0; pageNo < 25; pageNo++) {
            const page = await this.api.history(sessionId, cursor, 200, "forward");
            for (const item of page.items) {
                if (item.cursor != null) lastPageCursor = item.cursor;
                events.push(item);
            }
            if (!page.has_more || page.items.length === 0) break;
            cursor = page.last_cursor ?? lastPageCursor;
            if (!cursor) break;
        }
        if (!this.isCurrent(sessionId, generation)) return;

        this.persistedEvents = [];
        this.seenEventKeys.clear();
        for (const event of events) this.acceptEvent(event);
        this.lastCursor = lastPageCursor;
        this.applySnapshotState(snapshot);
        this.reconnecting = false;
        this.reconnectAttempt = 0;
        this.channelState = "connected";
        this.recompute();
    }

    private applySnapshotState(snapshot: RuntimeSessionSnapshot): void {
        const state = snapshot.state;
        const items = state.queue?.items ?? [];
        this.inbox = items.map(entry => ({
            id: String(entry.item_id ?? entry.id ?? ""),
            text: String(entry.text ?? ""),
            delivery: (String(entry.delivery ?? "QUEUE").toLowerCase() === "steer" ? "steer" : "queue") as "queue" | "steer",
        })).filter(item => item.id !== "");
        this.pendingApproval = parsePendingApproval(state.pending_approval);
    }

    private async runEventStream(sessionId: string, generation: number): Promise<void> {
        if (!this.isCurrent(sessionId, generation)) return;
        this.streamingSessionId = sessionId;
        try {
            const suffix = this.lastCursor ? `?cursor=${encodeURIComponent(this.lastCursor)}` : "";
            const iterable = this.channel.stream("GET", `${sessionPath(sessionId, "stream")}${suffix}`);
            const iterator = iterable[Symbol.asyncIterator]() as AsyncIterator<unknown>;
            this.activeIterator = iterator;
            while (this.isCurrent(sessionId, generation)) {
                const next = await iterator.next();
                if (next.done || !this.isCurrent(sessionId, generation)) break;
                const frame = next.value as {headers?: Record<string, unknown>; body?: unknown};
                const headers = frame?.headers ?? {};
                const statusCode = Number(headers.status_code ?? 200);
                if (statusCode >= 400) throw new Error(`事件流错误 (${statusCode})`);
                if (headers.is_final === true) break;
                const event = parseTimelineEvent(frame?.body);
                if (event) this.acceptLiveEvent(event);
            }
            if (this.streamingSessionId === sessionId) this.streamingSessionId = null;
            if (this.isCurrent(sessionId, generation)) {
                this.scheduleReconnect(sessionId, generation);
            }
        } catch (error) {
            if (this.streamingSessionId === sessionId) this.streamingSessionId = null;
            if (this.isCurrent(sessionId, generation) && !this.closed) {
                this.error = errorMessage(error);
                this.scheduleReconnect(sessionId, generation);
            }
        }
    }

    private scheduleReconnect(sessionId: string, generation: number): void {
        if (this.retryTimer || !this.isCurrent(sessionId, generation)) return;
        this.reconnecting = true;
        this.reconnectAttempt += 1;
        this.emit();
        this.retryTimer = setTimeout(() => {
            this.retryTimer = null;
            if (!this.isCurrent(sessionId, generation)) return;
            void this.recoverSession(sessionId, generation);
        }, this.reconnectIntervalMs);
    }

    private async recoverSession(sessionId: string, generation: number): Promise<void> {
        try {
            await this.channel.open();
        } catch {
            if (this.isCurrent(sessionId, generation)) this.scheduleReconnect(sessionId, generation);
            return;
        }
        try {
            await this.syncFromServer(sessionId, generation);
        } catch {
            if (this.isCurrent(sessionId, generation)) this.scheduleReconnect(sessionId, generation);
            return;
        }
        if (this.isCurrent(sessionId, generation)) {
            void this.runEventStream(sessionId, generation);
        }
    }

    private acceptLiveEvent(event: WireTimelineEvent): void {
        const body = event.body ?? {};
        if (event.type === "llm.text.delta") {
            const turnId = event.id ?? this.activeRunId ?? "live";
            const base = this.live && this.live.turnId === turnId
                ? this.live : {turnId, text: "", reasoning: ""};
            this.live = {...base, text: base.text + (body.text == null ? "" : String(body.text))};
            this.recompute();
            return;
        }
        if (event.type === "llm.reasoning.delta") {
            const turnId = event.id ?? this.activeRunId ?? "live";
            const base = this.live && this.live.turnId === turnId
                ? this.live : {turnId, text: "", reasoning: ""};
            this.live = {...base, reasoning: base.reasoning + (body.text == null ? "" : String(body.text))};
            this.recompute();
            return;
        }
        if (event.type === "queue.changed") {
            this.inbox = projectInboxFromEvent(event);
        } else if (event.type === "approval.requested") {
            this.pendingApproval = parsePendingApproval(body);
        } else if (event.type === "approval.decided") {
            this.pendingApproval = null;
        }
        this.acceptEvent(event);
        if (event.type === "message.assistant") {
            this.live = null;
        }
        if (event.type === "session.status") {
            this.live = null;
            if (body.status !== "PARKED") this.pendingApproval = null;
        }
        this.recompute();
    }

    private acceptEvent(event: WireTimelineEvent): void {
        const key = event.id ?? event.cursor ?? `${event.type}:${this.persistedEvents.length}`;
        if (this.seenEventKeys.has(key)) return;
        this.seenEventKeys.add(key);
        this.persistedEvents.push(event);
        this.persistedEvents.sort((left, right) =>
            (Number(left.cursor ?? 0)) - (Number(right.cursor ?? 0)));
        if (event.cursor != null) {
            if (this.lastCursor == null || Number(event.cursor) > Number(this.lastCursor)) {
                this.lastCursor = event.cursor;
            }
        }
    }

    private recompute(): void {
        const view = projectTimelineEvents(this.persistedEvents, this.now);
        this.messagesCache = withLiveBubble(view.messages, this.live, this.now);
        this.running = view.running;
        this.activeRunId = view.activeRunId;
        this.emit();
    }

    private reset(sessionId: string | null): number {
        this.stopTimers();
        this.stopEventStream();
        this.generation++;
        this.currentSessionId = sessionId;
        this.persistedEvents = [];
        this.seenEventKeys.clear();
        this.lastCursor = null;
        this.inbox = [];
        this.pendingApproval = null;
        this.live = null;
        this.messagesCache = [];
        this.activeRunId = null;
        this.running = false;
        this.reconnecting = false;
        this.reconnectAttempt = 0;
        this.loading = false;
        this.error = null;
        this.closed = false;
        return this.generation;
    }

    private stopTimers(): void {
        if (this.retryTimer) {
            clearTimeout(this.retryTimer);
            this.retryTimer = null;
        }
    }

    private stopEventStream(): void {
        this.streamingSessionId = null;
        const iterator = this.activeIterator;
        this.activeIterator = null;
        if (iterator && typeof iterator.return === "function") {
            void Promise.resolve(iterator.return()).catch(() => undefined);
        }
    }

    private userMessageIndex(messageId: string): number {
        const users = this.getSnapshot().messages.filter(m => m.role === "user");
        return users.findIndex(m => m.id === messageId);
    }

    private isCurrent(sessionId: string, generation: number): boolean {
        return !this.closed && this.currentSessionId === sessionId && this.generation === generation;
    }

    private build(): SessionSnapshot {
        return {
            sessionId: this.currentSessionId,
            inbox: this.inbox,
            messages: this.messagesCache,
            loading: this.loading,
            running: this.running,
            reconnecting: this.reconnecting,
            canResume: this.canResume,
            activeRunId: this.activeRunId,
            channelState: this.channelState,
            reconnectAttempt: this.reconnectAttempt,
            error: this.error,
            pendingApproval: this.pendingApproval,
        };
    }

    private emit(): void {
        this.snapshot = this.build();
        for (const listener of this.listeners) listener();
    }
}

function projectInboxFromEvent(event: WireTimelineEvent): InboxItem[] {
    const raw = event.body?.items;
    if (!Array.isArray(raw)) return [];
    const items: InboxItem[] = [];
    for (const entry of raw) {
        if (!entry || typeof entry !== "object") continue;
        const map = entry as Record<string, unknown>;
        const id = map.item_id == null ? "" : String(map.item_id);
        if (!id) continue;
        items.push({
            id,
            text: map.text == null ? "" : String(map.text),
            delivery: String(map.delivery ?? "QUEUE").toUpperCase() === "STEER" ? "steer" : "queue",
        });
    }
    return items;
}

function errorMessage(error: unknown): string {
    if (error instanceof Error) return error.message;
    return String(error);
}

export function createSessionManager(options: SessionManagerOptions): SessionManager {
    return new SessionManager(options);
}
