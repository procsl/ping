import {ChannelResponseError, type Channel} from "./channel";
import {mergeHistory} from "./history";
import {
    addToolCall,
    addUsage,
    appendDelta,
    applyToolResult,
    completeMessage,
    failMessage,
    updateMessage,
} from "./messages";
import {parseStreamEvent} from "./protocol";
import type {SessionApi} from "./session-api";
import type {SessionConfigInput, SessionConfigView} from "./types";
import type {
    ApprovalToolCall,
    ChatMessage,
    FileAttachment,
    MessageView,
    PendingApproval,
    SessionPage,
    SessionSnapshot,
    SessionState,
    SessionView,
    StreamEvent,
} from "./types";

export interface SessionManagerOptions {
    api: SessionApi;
    channel: Channel;
    pollIntervalMs?: number;
    reconnectIntervalMs?: number;
    recoveryTimeoutMs?: number;
    idGenerator?: () => string;
    now?: () => Date;
}

type StreamProgress = {
    offset: number;
};

type RetryWait = {
    timer: ReturnType<typeof setTimeout>;
    done: () => void;
};

export class SessionManager {

    private readonly api: SessionApi;
    private readonly channel: Channel;
    private readonly pollIntervalMs: number;
    private readonly reconnectIntervalMs: number;
    private readonly recoveryTimeoutMs: number;
    private readonly idGenerator: () => string;
    private readonly now: () => Date;
    private messages: ChatMessage[] = [];
    private loading = false;
    private running = false;
    private reconnecting = false;
    private canResume = false;
    private activeRunId: string | null = null;
    private channelState: SessionSnapshot["channelState"] = "connecting";
    private reconnectAttempt = 0;
    private unsubscribeConnection: (() => void) | null = null;
    private error: string | null = null;
    private generation = 0;
    private closed = false;
    private currentSessionId: string | null = null;
    private pendingApproval: PendingApproval | null = null;
    private pendingAssistantId: string | null = null;
    private pollTimer: ReturnType<typeof setTimeout> | null = null;
    private retryWait: RetryWait | null = null;
    private snapshot: SessionSnapshot;
    private readonly listeners = new Set<() => void>();

    constructor(options: SessionManagerOptions) {
        this.api = options.api;
        this.channel = options.channel;
        this.pollIntervalMs = options.pollIntervalMs ?? 2000;
        this.reconnectIntervalMs = options.reconnectIntervalMs ?? 1000;
        this.recoveryTimeoutMs = options.recoveryTimeoutMs ?? 60000;
        this.idGenerator = options.idGenerator ?? defaultId;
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

    createSession(title = "新会话", agentId?: number | null,
                  toolConfirmations?: Record<string, boolean> | null): Promise<SessionView> {
        return this.api.createSession(title, agentId, toolConfirmations);
    }

    findSession(sessionId: string): Promise<SessionView> {
        return this.api.findSession(sessionId);
    }

    sessionConfig(sessionId: string): Promise<SessionConfigView> {
        return this.api.findSessionConfig(sessionId);
    }

    updateSessionConfig(sessionId: string, input: SessionConfigInput): Promise<SessionConfigView> {
        return this.api.updateSessionConfig(sessionId, input);
    }

    deleteSession(sessionId: string): Promise<void> {
        return this.api.deleteSession(sessionId);
    }

    async branchFromMessage(messageId: string): Promise<SessionView> {
        const sessionId = this.currentSessionId;
        if (!sessionId) {
            throw new Error("当前没有会话");
        }
        const userMessageIndex = this.userMessageIndex(messageId);
        if (userMessageIndex < 0) {
            throw new Error("只能从用户消息创建新会话");
        }
        const branch = await this.api.branchSession(sessionId, userMessageIndex);
        await this.loadSession(branch.id);
        return branch;
    }

    async rewindToMessage(messageId: string): Promise<void> {
        const sessionId = this.currentSessionId;
        if (!sessionId) {
            throw new Error("当前没有会话");
        }
        const userMessageIndex = this.userMessageIndex(messageId);
        if (userMessageIndex < 0) {
            throw new Error("只能撤销到用户消息");
        }
        await this.api.rewindSession(sessionId, userMessageIndex);
        await this.loadSession(sessionId);
    }

    private userMessageIndex(messageId: string): number {
        let index = 0;
        for (const message of this.messages) {
            if (message.role !== "user") {
                continue;
            }
            if (message.id === messageId) {
                return index;
            }
            index++;
        }
        return -1;
    }

    state(sessionId: string): Promise<SessionState> {
        return this.api.state(sessionId);
    }

    findMessages(sessionId: string) {
        return this.api.findMessages(sessionId);
    }

    async loadSession(sessionId: string): Promise<void> {
        const generation = this.reset(sessionId);
        this.loading = true;
        this.emit();
        let items: MessageView[];
        let state: SessionState;
        try {
            [items, state] = await Promise.all([
                this.api.findMessages(sessionId),
                this.api.state(sessionId),
            ]);
        } catch (error) {
            if (generation === this.generation) {
                this.loading = false;
                this.emit();
            }
            throw error;
        }
        if (generation !== this.generation) {
            return;
        }
        this.loading = false;
        this.messages = mergeHistory(items, this.now);
        this.applyLoadedState(sessionId, state, generation);
        if (state.stopReason === "ERROR" && this.messages.at(-1)?.role !== "error") {
            this.messages = [
                ...this.messages,
                this.newErrorMessage("上一轮回复失败，未收到模型响应。"),
            ];
        }
        this.emit();
        if (state.status === "RUNNING" && !this.pendingApproval) {
            void this.attachToRunningTurn(sessionId, generation);
        }
    }

    clearSession(): void {
        this.reset(null);
        this.emit();
    }

    async chat(sessionId: string, text: string,
               fileIds: string[] = [], attachments: FileAttachment[] = [],
               modelFileIds?: string[]): Promise<void> {
        if (!text.trim() && fileIds.length === 0) {
            throw new Error("消息内容和附件不能同时为空");
        }
        this.stopTimers();
        const generation = ++this.generation;
        this.closed = false;
        this.currentSessionId = sessionId;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        this.messages = this.messages.map(message =>
            message.role === "assistant" && message.status === "running"
                ? {...message, status: "incomplete"} : message);
        const assistant = this.newAssistantMessage();
        this.messages = [...this.messages, this.newUserMessage(text, attachments), assistant];
        this.pendingAssistantId = assistant.id;
        this.activeRunId = assistant.id;
        this.running = true;
        this.reconnecting = false;
        this.canResume = false;
        this.error = null;
        this.emit();
        await this.streamInto(
            generation,
            sessionId,
            assistant.id,
            sessionPath(sessionId, "messages"),
            {
                text,
                ...(fileIds.length > 0 ? {file_ids: fileIds} : {}),
                ...(modelFileIds && modelFileIds.length > 0 ? {model_file_ids: modelFileIds} : {}),
            },
        );
    }

    async decide(choices: Record<string, boolean>, message = ""): Promise<void> {
        const sessionId = this.currentSessionId;
        const approval = this.pendingApproval;
        const assistantId = this.pendingAssistantId;
        if (!sessionId || !approval || !assistantId) {
            return;
        }
        this.stopTimers();
        const generation = ++this.generation;
        this.pendingApproval = null;
        this.activeRunId = assistantId;
        this.running = true;
        this.reconnecting = false;
        this.canResume = false;
        this.error = null;
        this.emit();
        await this.streamInto(
            generation,
            sessionId,
            assistantId,
            sessionPath(sessionId, "decisions"),
            toDecisionBody(approval, choices, message),
        );
    }

    async cancel(): Promise<void> {
        const sessionId = this.currentSessionId;
        this.stopTimers();
        this.generation++;
        this.running = false;
        this.reconnecting = false;
        this.canResume = false;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        if (sessionId) {
            await this.requestCancel(sessionId);
        }
        this.markLastAssistantIncomplete();
        this.emit();
    }

    async retryConnection(): Promise<void> {
        this.wakeRetry();
        try {
            await this.channel.open();
        } catch (error) {
            if (!this.closed) {
                this.error = errorMessage(error);
                this.emit();
            }
        }
    }

    async resumeRun(): Promise<void> {
        const sessionId = this.currentSessionId;
        if (!sessionId || this.closed || this.running) {
            return;
        }
        this.stopTimers();
        const generation = ++this.generation;
        this.running = true;
        this.reconnecting = true;
        this.canResume = false;
        this.error = null;
        this.emit();

        if (await this.reconcileFromHttp(sessionId, generation)) {
            return;
        }
        const assistantId = this.prepareReplayAssistant();
        this.pendingAssistantId = assistantId;
        this.emit();
        await this.recoverAfterDisconnect(
            generation,
            sessionId,
            assistantId,
            {offset: 0},
            new Error("正在恢复会话回复"),
            true,
        );
    }

    close(): void {
        this.closed = true;
        this.generation++;
        this.stopTimers();
        this.unsubscribeConnection?.();
        this.unsubscribeConnection = null;
        this.channel.close();
    }

    clearError(): void {
        if (this.error === null) {
            return;
        }
        this.error = null;
        this.emit();
    }

    private reset(sessionId: string | null): number {
        this.stopTimers();
        this.generation++;
        this.currentSessionId = sessionId;
        this.messages = [];
        this.loading = false;
        this.running = false;
        this.reconnecting = false;
        this.canResume = false;
        this.activeRunId = null;
        this.error = null;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        return this.generation;
    }

    private applyLoadedState(sessionId: string,
                             state: SessionState,
                             generation: number): void {
        this.pendingApproval = state.pendingApproval ?? null;
        if (this.pendingApproval) {
            this.preparePendingApproval();
            return;
        }
        if (state.status !== "RUNNING") {
            return;
        }
        this.running = true;
        this.markLastAssistantRunning();
        this.schedulePoll(sessionId, generation);
    }

    private preparePendingApproval(): void {
        const last = this.messages.at(-1);
        if (last?.role === "assistant") {
            last.status = "running";
            this.pendingAssistantId = last.id;
            return;
        }
        const assistant = this.newAssistantMessage();
        this.messages.push(assistant);
        this.pendingAssistantId = assistant.id;
    }

    private markLastAssistantRunning(): void {
        const last = this.messages.at(-1);
        if (last?.role === "assistant") {
            last.status = "running";
        }
    }

    private markLastAssistantIncomplete(): void {
        const last = this.messages.at(-1);
        if (last?.role === "assistant" && last.status === "running") {
            last.status = "incomplete";
        }
    }

    private newUserMessage(text: string, attachments: FileAttachment[] = []): ChatMessage {
        return {
            id: this.idGenerator(),
            role: "user",
            text,
            reasoning: "",
            tools: [],
            parts: text ? [{type: "text", text}] : [],
            attachments: attachments.length > 0 ? [...attachments] : undefined,
            status: "complete",
            createdAt: this.now(),
        };
    }

    private newAssistantMessage(): ChatMessage {
        return {
            id: this.idGenerator(),
            role: "assistant",
            text: "",
            reasoning: "",
            tools: [],
            parts: [],
            status: "running",
            createdAt: this.now(),
        };
    }

    private newErrorMessage(text: string): ChatMessage {
        return {
            id: this.idGenerator(),
            role: "error",
            text,
            reasoning: "",
            tools: [],
            parts: [],
            status: "incomplete",
            createdAt: this.now(),
        };
    }

    private stopTimers(): void {
        this.stopPolling();
        if (this.retryWait) {
            clearTimeout(this.retryWait.timer);
            const done = this.retryWait.done;
            this.retryWait = null;
            done();
        }
    }

    private wakeRetry(): void {
        if (this.retryWait) {
            clearTimeout(this.retryWait.timer);
            const done = this.retryWait.done;
            this.retryWait = null;
            done();
        }
    }

    private stopPolling(): void {
        if (this.pollTimer !== null) {
            clearTimeout(this.pollTimer);
            this.pollTimer = null;
        }
    }

    private waitRetry(): Promise<void> {
        return new Promise<void>(resolve => {
            const timer = setTimeout(() => {
                if (this.retryWait?.timer === timer) {
                    this.retryWait = null;
                }
                resolve();
            }, this.reconnectIntervalMs);
            this.retryWait = {timer, done: resolve};
        });
    }

    private schedulePoll(sessionId: string, generation: number): void {
        this.stopPolling();
        this.pollTimer = setTimeout(() => {
            void this.pollState(sessionId, generation);
        }, this.pollIntervalMs);
    }

    private async pollState(sessionId: string, generation: number): Promise<void> {
        this.pollTimer = null;
        if (!this.isCurrent(sessionId, generation)) {
            return;
        }
        try {
            const state = await this.api.state(sessionId);
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            if (state.status === "RUNNING") {
                this.schedulePoll(sessionId, generation);
                return;
            }
            await this.loadSession(sessionId);
        } catch (error) {
            if (generation !== this.generation) {
                return;
            }
            this.running = false;
            this.error = errorMessage(error);
            this.emit();
        }
    }

    private isCurrent(sessionId: string, generation: number): boolean {
        return !this.closed
            && generation === this.generation
            && this.currentSessionId === sessionId;
    }

    private async requestCancel(sessionId: string): Promise<void> {
        try {
            await this.channel.open();
            await this.channel.request(
                "POST",
                sessionPath(sessionId, "cancel"),
                {},
            );
        } catch (error) {
            this.error = errorMessage(error);
        }
    }

    private async streamInto(generation: number,
                             sessionId: string,
                             assistantId: string,
                             path: string,
                             body: unknown): Promise<void> {
        const progress: StreamProgress = {offset: 0};
        try {
            await this.channel.open();
        } catch (error) {
            await this.recoverAfterDisconnect(
                generation, sessionId, assistantId, progress, error);
            return;
        }
        if (generation !== this.generation) {
            return;
        }
        try {
            await this.consumeStream(generation, assistantId, path, body, progress);
            if (generation !== this.generation) {
                return;
            }
            this.finishStream(assistantId);
            this.running = false;
            this.reconnecting = false;
            this.canResume = false;
            this.emit();
        } catch (error) {
            if (generation !== this.generation) {
                return;
            }
            if (error instanceof ChannelResponseError) {
                this.failStream(generation, assistantId, error);
                return;
            }
            await this.recoverAfterDisconnect(
                generation, sessionId, assistantId, progress, error);
        }
    }

    private async recoverAfterDisconnect(generation: number,
                                         sessionId: string,
                                         assistantId: string,
                                         progress: StreamProgress,
                                         cause: unknown,
                                         replayFromStart = false): Promise<void> {
        const deadline = Date.now() + this.recoveryTimeoutMs;
        this.reconnecting = true;
        this.running = true;
        this.error = null;
        this.markLastAssistantRunning();
        this.emit();

        while (this.isCurrent(sessionId, generation)) {
            try {
                await this.channel.open();
                if (!this.isCurrent(sessionId, generation)) {
                    return;
                }
                await this.consumeStream(
                    generation,
                    assistantId,
                    sessionPath(sessionId, "resume"),
                    {offset: progress.offset},
                    progress,
                    replayFromStart && progress.offset === 0,
                );
            } catch (error) {
                if (!this.isCurrent(sessionId, generation)) {
                    return;
                }
                cause = error;
            }
            if (await this.reconcileFromHttp(sessionId, generation)) {
                return;
            }
            if (Date.now() >= deadline) {
                this.failStream(generation, assistantId,
                    cause instanceof Error ? cause : new Error("会话恢复超时"), true);
                return;
            }
            await this.waitRetry();
        }
    }

    private async reconcileFromHttp(sessionId: string, generation: number): Promise<boolean> {
        let items: MessageView[];
        let state: SessionState;
        try {
            [items, state] = await Promise.all([
                this.api.findMessages(sessionId),
                this.api.state(sessionId),
            ]);
        } catch {
            return false;
        }
        if (!this.isCurrent(sessionId, generation) || state.status === "RUNNING") {
            return false;
        }
        const localUsers = this.messages.filter(message => message.role === "user").length;
        const historyUsers = items.filter(item => item.type === "user").length;
        if (historyUsers < localUsers) {
            return false;
        }
        this.stopPolling();
        this.messages = mergeHistory(items, this.now);
        this.pendingApproval = state.pendingApproval ?? null;
        this.reconnecting = false;
        this.running = false;
        this.canResume = false;
        this.error = null;
        if (this.pendingApproval) {
            this.preparePendingApproval();
        } else {
            this.pendingAssistantId = null;
            if (state.stopReason === "ERROR" && this.messages.at(-1)?.role !== "error") {
                this.messages = [
                    ...this.messages,
                    this.newErrorMessage("上一轮回复失败，未收到模型响应。"),
                ];
            }
        }
        this.emit();
        return true;
    }

    private async attachToRunningTurn(sessionId: string, generation: number): Promise<void> {
        const assistantId = this.prepareReplayAssistant();
        this.pendingAssistantId = assistantId;
        this.running = true;
        this.emit();
        const progress: StreamProgress = {offset: 0};
        try {
            await this.channel.open();
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            await this.consumeStream(
                generation,
                assistantId,
                sessionPath(sessionId, "resume"),
                {offset: 0},
                progress,
                true,
            );
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            if (!await this.reconcileFromHttp(sessionId, generation)) {
                this.schedulePoll(sessionId, generation);
            }
        } catch (error) {
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            if (error instanceof ChannelResponseError) {
                this.schedulePoll(sessionId, generation);
                return;
            }
            await this.recoverAfterDisconnect(
                generation, sessionId, assistantId, progress, error);
        }
    }

    private prepareReplayAssistant(): string {
        let lastUserIndex = -1;
        for (let index = this.messages.length - 1; index >= 0; index--) {
            if (this.messages[index].role === "user") {
                lastUserIndex = index;
                break;
            }
        }
        const last = this.messages.at(-1);
        if (last?.role === "assistant" && this.messages.length - 1 > lastUserIndex) {
            const reused: ChatMessage = {
                ...last,
                status: "running",
            };
            this.messages = [...this.messages.slice(0, -1), reused];
            return reused.id;
        }
        const created = this.newAssistantMessage();
        this.messages = [...this.messages, created];
        return created.id;
    }

    private resetAssistantContent(assistantId: string): void {
        this.messages = updateMessage(this.messages, assistantId, message => ({
            ...message,
            text: "",
            reasoning: "",
            tools: [],
            parts: [],
            usage: undefined,
            status: "running",
        }));
    }

    private async consumeStream(generation: number,
                                assistantId: string,
                                path: string,
                                body: unknown,
                                progress: StreamProgress,
                                resetOnFirstEvent = false): Promise<void> {
        let shouldReset = resetOnFirstEvent;
        for await (const frame of this.channel.stream("POST", path, body)) {
            if (generation !== this.generation) {
                return;
            }
            if (frame.headers?.is_final === true) {
                const status = Number(frame.headers?.status_code ?? 200);
                if (status >= 400) {
                    throw new ChannelResponseError(
                        status,
                        frameErrorMessage(frame.body, status),
                        frameErrorCode(frame.body),
                    );
                }
                return;
            }
            const event = parseStreamEvent(frame.body);
            if (event) {
                if (shouldReset) {
                    this.resetAssistantContent(assistantId);
                    shouldReset = false;
                }
                this.accept(assistantId, event);
            }
            progress.offset++;
        }
    }

    private finishStream(assistantId: string): void {
        if (this.pendingApproval) {
            return;
        }
        this.messages = updateMessage(this.messages, assistantId, message =>
            message.status === "running" ? {...message, status: "complete"} : message);
        this.pendingAssistantId = null;
    }

    private failStream(generation: number,
                       assistantId: string,
                       error: unknown,
                       resumable = false): void {
        if (generation !== this.generation) {
            return;
        }
        this.messages = [
            ...failMessage(this.messages, assistantId),
            this.newErrorMessage(errorMessage(error)),
        ];
        this.running = false;
        this.reconnecting = false;
        this.canResume = resumable;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        this.error = null;
        this.emit();
    }

    private accept(assistantId: string, event: StreamEvent): void {
        switch (event.type) {
            case "llm.text.delta":
                this.apply(appendDelta(this.messages, assistantId, "text", event.text));
                break;
            case "llm.reasoning.delta":
                this.apply(appendDelta(this.messages, assistantId, "reasoning", event.text));
                break;
            case "llm.tool_call":
                this.apply(addToolCall(this.messages, assistantId, event.toolCall));
                break;
            case "llm.tool_result":
                this.apply(applyToolResult(this.messages, assistantId, event.toolResult));
                break;
            case "llm.usage":
                this.apply(addUsage(this.messages, assistantId, event.usage));
                break;
            case "llm.approval_required":
                this.pendingApproval = event.approval;
                this.pendingAssistantId = assistantId;
                break;
            case "llm.done":
                this.apply(completeMessage(
                    this.messages, assistantId, event.reason, event.usage, this.now()));
                break;
            case "llm.error":
                this.messages = [
                    ...failMessage(this.messages, assistantId),
                    this.newErrorMessage(event.message),
                ];
                this.emit();
                break;
            default:
                break;
        }
    }

    private apply(messages: ChatMessage[]): void {
        this.messages = messages;
        this.emit();
    }

    private emit(): void {
        this.snapshot = this.build();
        this.listeners.forEach(listener => listener());
    }

    private build(): SessionSnapshot {
        return {
            sessionId: this.currentSessionId,
            messages: this.messages,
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
}

export function createSessionManager(options: SessionManagerOptions): SessionManager {
    return new SessionManager(options);
}

function toDecisionBody(approval: PendingApproval,
                        choices: Record<string, boolean>,
                        message: string) {
    return {
        question_id: approval.questionId,
        decisions: approval.toolCalls.map(call =>
            toDecision(call, choices, message)),
    };
}

function toDecision(call: ApprovalToolCall,
                    choices: Record<string, boolean>,
                    message: string) {
    const approved = call.awaitingDecision
        ? choices[call.key] ?? true : true;
    return {
        tool_call_id: call.key,
        approved,
        message: call.awaitingDecision && !approved ? message : "",
    };
}

function sessionPath(sessionId: string, action: string): string {
    return `/v1/ai/sessions/${encodeURIComponent(sessionId)}/${action}`;
}

function frameErrorMessage(body: unknown, status: number): string {
    if (body && typeof body === "object" && "error_message" in body) {
        const message = (body as Record<string, unknown>).error_message;
        if (typeof message === "string" && message.length > 0) {
            return message;
        }
    }
    return `通道请求失败 (${status})`;
}

function frameErrorCode(body: unknown): string | undefined {
    if (body && typeof body === "object" && "error_code" in body) {
        const code = (body as Record<string, unknown>).error_code;
        return typeof code === "string" ? code : undefined;
    }
    return undefined;
}

function defaultId(): string {
    if (typeof crypto !== "undefined" && "randomUUID" in crypto) {
        return crypto.randomUUID();
    }
    return `${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

function errorMessage(error: unknown): string {
    return error instanceof Error ? error.message : String(error);
}
