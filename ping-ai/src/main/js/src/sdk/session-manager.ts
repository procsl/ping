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
    InboxItem,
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
    private readonly unconfirmedUserIds = new Set<string>();
    private inbox: InboxItem[] = [];
    private inboxTimer: ReturnType<typeof setTimeout> | null = null;
    private inboxTrailingTimer: ReturnType<typeof setTimeout> | null = null;
    private followingInbox = false;
    private inboxMutationSeq = 0;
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
        const generation = this.generation;
        const userMessageIndex = this.userMessageIndex(messageId);
        if (userMessageIndex < 0) {
            throw new Error("只能从用户消息创建新会话");
        }
        const branch = await this.api.branchSession(sessionId, userMessageIndex);
        if (this.isCurrent(sessionId, generation)) {
            await this.loadSession(branch.id);
        }
        return branch;
    }

    async rewindToMessage(messageId: string): Promise<void> {
        const sessionId = this.currentSessionId;
        if (!sessionId) {
            throw new Error("当前没有会话");
        }
        const generation = this.generation;
        const userMessageIndex = this.userMessageIndex(messageId);
        if (userMessageIndex < 0) {
            throw new Error("只能撤销到用户消息");
        }
        await this.api.rewindSession(sessionId, userMessageIndex);
        if (this.isCurrent(sessionId, generation)) {
            await this.loadSession(sessionId);
        }
    }

    private userMessageIndex(messageId: string): number {
        let index = 0;
        for (const message of this.messages) {
            if (message.role !== "user" || this.unconfirmedUserIds.has(message.id)) {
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
            void this.refreshInboxNow(sessionId);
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
        this.unconfirmedUserIds.clear();
        this.applyLoadedState(sessionId, state, generation);
        if (state.stopReason === "ERROR" && this.messages.at(-1)?.role !== "error") {
            this.messages = [
                ...this.messages,
                this.newErrorMessage("上一轮回复失败，未收到模型响应。"),
            ];
        }
        this.emit();
        if (state.status === "RUNNING" && !this.pendingApproval) {
            void this.attachToRunningTurn(sessionId, generation)
                .then(() => this.kickInboxFollow(sessionId));
        } else {
            void this.refreshInboxNow(sessionId).then(() => this.kickInboxFollow(sessionId));
        }
    }

    clearSession(): void {
        this.reset(null);
        this.emit();
    }

    async chat(sessionId: string, text: string,
               fileIds: string[] = [], attachments: FileAttachment[] = [],
               modelFileIds?: string[]): Promise<void> {
        const modelIds = modelFileIds ?? [];
        if (!text.trim() && fileIds.length === 0 && modelIds.length === 0) {
            throw new Error("消息内容和附件不能同时为空");
        }
        if (this.running) {
            throw new Error("会话正在运行中，请使用排队或引导发送");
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
        const userMessage = this.newUserMessage(text, attachments);
        this.unconfirmedUserIds.add(userMessage.id);
        this.messages = [...this.messages, userMessage, assistant];
        this.pendingAssistantId = assistant.id;
        this.activeRunId = assistant.id;
        this.running = true;
        this.reconnecting = false;
        this.canResume = false;
        this.error = null;
        this.emit();
        this.ensureInboxTimer();
        await this.streamInto(
            generation,
            sessionId,
            assistant.id,
            sessionPath(sessionId, "messages"),
            {
                text,
                ...(fileIds.length > 0 ? {file_ids: fileIds} : {}),
                ...(modelIds.length > 0 ? {model_file_ids: modelIds} : {}),
            },
        );
        this.kickInboxFollow(sessionId);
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
        this.ensureInboxTimer();
        await this.streamInto(
            generation,
            sessionId,
            assistantId,
            sessionPath(sessionId, "decisions"),
            toDecisionBody(approval, choices, message),
        );
        this.kickInboxFollow(sessionId);
    }

    async cancel(): Promise<void> {
        const sessionId = this.currentSessionId;
        if (!sessionId) {
            return;
        }
        this.stopTimers();
        const generation = ++this.generation;
        this.running = false;
        this.reconnecting = false;
        this.canResume = false;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        this.emit();
        try {
            await this.channel.open();
            await this.channel.request(
                "POST",
                sessionPath(sessionId, "cancel"),
                {},
            );
            if (this.isCurrent(sessionId, generation)) {
                this.markLastAssistantIncomplete();
                this.emit();
            }
        } catch (error) {
            if (this.isCurrent(sessionId, generation)) {
                this.error = errorMessage(error);
                this.emit();
                await this.loadSession(sessionId).catch(() => undefined);
            }
        }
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
        this.stopInboxTimer();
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
        this.stopInboxTimer();
        this.inbox = [];
        this.followingInbox = false;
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
        this.unconfirmedUserIds.clear();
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
    }

    private preparePendingApproval(): void {
        const last = this.messages.at(-1);
        if (last?.role === "assistant") {
            this.messages = [...this.messages.slice(0, -1), {...last, status: "running"}];
            this.pendingAssistantId = last.id;
            return;
        }
        const assistant = this.newAssistantMessage();
        this.messages = [...this.messages, assistant];
        this.pendingAssistantId = assistant.id;
    }

    private markLastAssistantRunning(): void {
        const last = this.messages.at(-1);
        if (last?.role === "assistant") {
            this.messages = [...this.messages.slice(0, -1), {...last, status: "running"}];
        }
    }

    private markLastAssistantIncomplete(): void {
        const last = this.messages.at(-1);
        if (last?.role === "assistant" && last.status === "running") {
            this.messages = [...this.messages.slice(0, -1), {...last, status: "incomplete"}];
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
        this.wakeRetry();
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
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            this.error = errorMessage(error);
            this.schedulePoll(sessionId, generation);
            this.emit();
        }
    }

    private isCurrent(sessionId: string, generation: number): boolean {
        return !this.closed
            && generation === this.generation
            && this.currentSessionId === sessionId;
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
            this.ensureInboxTimer();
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
                if (error instanceof ChannelResponseError
                    && error.statusCode >= 400 && error.statusCode < 500
                    && error.statusCode !== 409) {
                    if (await this.reconcileFromHttp(sessionId, generation)) {
                        return;
                    }
                    if (this.isCurrent(sessionId, generation)) {
                        this.failStream(generation, assistantId, error);
                    }
                    return;
                }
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
        const localUsers = this.messages.filter(message =>
            message.role === "user" && !this.unconfirmedUserIds.has(message.id)).length;
        const historyUsers = items.filter(item => item.type === "user").length;
        if (historyUsers < localUsers) {
            return false;
        }
        this.stopPolling();
        this.messages = mergeHistory(items, this.now);
        this.unconfirmedUserIds.clear();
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
                this.unconfirmedUserIds.clear();
                return;
            }
            const event = parseStreamEvent(frame.body);
            if (event) {
                if (shouldReset) {
                    this.resetAssistantContent(assistantId);
                    shouldReset = false;
                }
                this.unconfirmedUserIds.clear();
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
        const failedMessages = failMessage(this.messages, assistantId);
        const nextMessages = !resumable && error instanceof ChannelResponseError
            ? failedMessages.filter(message => !this.unconfirmedUserIds.has(message.id))
            : failedMessages;
        this.messages = [
            ...nextMessages,
            this.newErrorMessage(errorMessage(error)),
        ];
        if (!resumable || error instanceof ChannelResponseError) {
            this.unconfirmedUserIds.clear();
        }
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
            case "inbox.changed":
                void this.refreshInboxNow(this.currentSessionId ?? "");
                break;
            case "inbox.steered": {
                const item = event.item;
                const localId = `steer-${item.id}`;
                this.inbox = this.inbox.filter(entry => entry.id !== item.id);
                if (!this.messages.some(message => message.id === localId)) {
                    const userMessage: ChatMessage = {
                        id: localId,
                        role: "user",
                        text: item.text,
                        reasoning: "",
                        tools: [],
                        parts: item.text ? [{type: "text", text: item.text}] : [],
                        attachments: item.attachments,
                        status: "complete",
                        createdAt: item.createdAt ? new Date(item.createdAt) : this.now(),
                    };
                    const idx = this.messages.findIndex(message => message.id === assistantId);
                    this.messages = idx >= 0
                        ? [...this.messages.slice(0, idx), userMessage, ...this.messages.slice(idx)]
                        : [...this.messages, userMessage];
                }
                this.emit();
                break;
            }
            default:
                break;
        }
    }

    private apply(messages: ChatMessage[]): void {
        this.messages = messages;
        this.emit();
    }

    async refreshInbox(sessionId?: string): Promise<void> {
        await this.refreshInboxNow(sessionId ?? this.currentSessionId);
        this.ensureInboxTimer();
    }

    async queueOrSteer(sessionId: string, text: string,
                       fileIds: string[], modelFileIds: string[] | undefined,
                       mode: "queue" | "steer", first = false): Promise<void> {
        this.closed = false;
        this.currentSessionId = sessionId;
        this.inboxMutationSeq++;
        const mutation = this.inboxMutationSeq;
        const items = await this.api.addInbox(sessionId, {
            text, fileIds, modelFileIds, delivery: mode, first,
        });
        if (this.currentSessionId !== sessionId || this.closed || mutation !== this.inboxMutationSeq) {
            return;
        }
        this.inbox = items;
        this.emit();
        this.ensureInboxTimer();
        this.kickInboxFollow(sessionId);
    }

    async inboxAction(itemId: string,
                      action: "remove" | "undo" | "reorder" | "to_queue" | "steer_now",
                      orderedIds?: string[]): Promise<InboxItem | undefined> {
        const sessionId = this.currentSessionId;
        if (!sessionId) {
            return undefined;
        }
        const removed = this.inbox.find(item => item.id === itemId);
        this.inboxMutationSeq++;
        const mutation = this.inboxMutationSeq;
        const items = await this.api.inboxAction(sessionId, {itemId, action, orderedIds});
        if (this.currentSessionId !== sessionId || this.closed || mutation !== this.inboxMutationSeq) {
            return undefined;
        }
        this.inbox = items;
        this.emit();
        this.ensureInboxTimer();
        this.kickInboxFollow(sessionId);
        return action === "undo" ? removed : undefined;
    }

    private async refreshInboxNow(sessionId: string | null): Promise<void> {
        if (!sessionId || this.closed || typeof this.api.inbox !== "function") {
            return;
        }
        const mutation = this.inboxMutationSeq;
        try {
            const items = await this.api.inbox(sessionId);
            if (this.currentSessionId !== sessionId || this.closed || mutation !== this.inboxMutationSeq) {
                return;
            }
            if (!sameInbox(this.inbox, items)) {
                this.inbox = items;
                this.emit();
            }
        } catch {
            // 网络异常时保留本地快照，下一轮重试
        }
        this.ensureInboxTimer();
    }

    private ensureInboxTimer(): void {
        if (this.inboxTimer !== null) {
            clearTimeout(this.inboxTimer);
            this.inboxTimer = null;
        }
        if (this.closed || !this.currentSessionId || (this.inbox.length === 0 && !this.running)) {
            return;
        }
        this.inboxTimer = setTimeout(() => {
            this.inboxTimer = null;
            void this.refreshInboxNow(this.currentSessionId).then(() => {
                if (!this.running && this.inbox.some(item => item.delivery === "queue")) {
                    this.kickInboxFollow(this.currentSessionId ?? "");
                }
            });
        }, 1500);
    }

    private stopInboxTimer(): void {
        if (this.inboxTimer !== null) {
            clearTimeout(this.inboxTimer);
            this.inboxTimer = null;
        }
        if (this.inboxTrailingTimer !== null) {
            clearTimeout(this.inboxTrailingTimer);
            this.inboxTrailingTimer = null;
        }
    }

    private kickInboxFollow(sessionId: string): void {
        if (this.closed || this.running || this.followingInbox || this.currentSessionId !== sessionId) {
            return;
        }
        if (this.pendingApproval) {
            return;
        }
        void this.runInboxFollowLoop(sessionId, this.generation);
    }

    private async runInboxFollowLoop(sessionId: string, generation: number): Promise<void> {
        if (this.followingInbox) {
            return;
        }
        this.followingInbox = true;
        try {
            for (let round = 0; round < 50; round++) {
                if (this.closed || this.running || generation !== this.generation
                    || this.currentSessionId !== sessionId || this.pendingApproval) {
                    return;
                }
                const state = await this.api.state(sessionId).catch(() => null);
                await this.refreshInboxNow(sessionId);
                if (!state || this.closed || this.running || generation !== this.generation
                    || this.currentSessionId !== sessionId) {
                    return;
                }
                if (state.status !== "RUNNING") {
                    await this.reconcileFromHttp(sessionId, generation);
                    return;
                }
                await this.refreshMessagesDuringRun(sessionId, generation);
                if (this.closed || this.running || generation !== this.generation) {
                    return;
                }
                await this.attachToRunningTurn(sessionId, generation);
                this.stopPolling();
                if (generation !== this.generation || this.closed) {
                    return;
                }
                this.running = false;
                this.emit();
            }
        } finally {
            this.followingInbox = false;
            this.ensureInboxTimer();
            if (!this.closed && this.currentSessionId === sessionId
                && generation === this.generation && !this.running && !this.pendingApproval) {
                this.inboxTrailingTimer = setTimeout(() => {
                    this.inboxTrailingTimer = null;
                    void this.api.state(sessionId).then(st => {
                        if (st.status === "RUNNING") {
                            this.kickInboxFollow(sessionId);
                        }
                    }).catch(() => undefined);
                }, 500);
            }
        }
    }

    private async refreshMessagesDuringRun(sessionId: string, generation: number): Promise<void> {
        try {
            const items = await this.api.findMessages(sessionId);
            if (this.closed || this.running || generation !== this.generation
                || this.currentSessionId !== sessionId) {
                return;
            }
            this.messages = mergeHistory(items, this.now);
            this.emit();
        } catch {
            // 拉取历史失败时仍尝试直接附加流
        }
    }

    private emit(): void {
        this.snapshot = this.build();
        this.listeners.forEach(listener => listener());
    }

    private build(): SessionSnapshot {
        return {
            sessionId: this.currentSessionId,
            inbox: this.inbox,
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

function sameInbox(a: InboxItem[], b: InboxItem[]): boolean {
    if (a.length !== b.length) return false;
    return a.every((item, idx) => {
        const other = b[idx];
        return item.id === other.id && item.delivery === other.delivery
            && item.text === other.text && (item.attachments?.length ?? 0) === (other.attachments?.length ?? 0);
    });
}
