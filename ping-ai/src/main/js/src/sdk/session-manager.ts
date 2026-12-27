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
import {
    defaultId,
    frameErrorCode,
    frameErrorMessage,
    pendingInboxItems,
    sameInbox,
    sessionPath,
    toDecisionBody,
} from "./session-state";
import type {SessionApi} from "./session-api";
import type {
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
    ownsChannel?: boolean;
    idGenerator?: () => string;
    now?: () => Date;
}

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
    private readonly ownsChannel: boolean;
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
    private queuedSend = false;
    private readonly unconfirmedUserIds = new Set<string>();
    private inbox: InboxItem[] = [];
    private inboxTimer: ReturnType<typeof setTimeout> | null = null;
    private pollTimer: ReturnType<typeof setTimeout> | null = null;
    private retryWait: RetryWait | null = null;
    private inboxMutationSeq = 0;
    private snapshot: SessionSnapshot;
    private readonly listeners = new Set<() => void>();

    constructor(options: SessionManagerOptions) {
        this.api = options.api;
        this.channel = options.channel;
        this.pollIntervalMs = options.pollIntervalMs ?? 2000;
        this.reconnectIntervalMs = options.reconnectIntervalMs ?? 1000;
        this.recoveryTimeoutMs = options.recoveryTimeoutMs ?? 60000;
        this.ownsChannel = options.ownsChannel ?? true;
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

    findSession(sessionId: string): Promise<SessionView> {
        return this.api.findSession(sessionId);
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
        const branch = await this.api.createSession({
            sourceSessionId: sessionId,
            userMessageIndex,
        });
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
        await this.api.updateSession(sessionId, {userMessageIndex});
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

    findMessages(sessionId: string): Promise<MessageView[]> {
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
                this.error = errorMessage(error);
                this.emit();
            }
            throw error;
        }
        if (generation !== this.generation) {
            return;
        }
        this.loading = false;
        this.applyHistoryAndState(items, state);
        this.emit();
        if (this.running) {
            this.schedulePoll(sessionId, generation);
        } else {
            this.ensureInboxTimer();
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
        const clientMessageId = this.idGenerator();
        if (this.running || this.reconnecting) {
            await this.queueOrSteer(sessionId, text, fileIds, modelFileIds, "queue", false, clientMessageId);
            return;
        }
        this.stopTimers();
        const generation = ++this.generation;
        this.closed = false;
        this.currentSessionId = sessionId;
        this.queuedSend = false;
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
        await this.streamInto(
            generation,
            sessionId,
            assistant.id,
            sessionPath(sessionId, "messages"),
            {
                text,
                client_message_id: clientMessageId,
                ...(fileIds.length > 0 ? {file_ids: fileIds} : {}),
                ...(modelIds.length > 0 ? {model_file_ids: modelIds} : {}),
            },
        );
        this.ensureInboxTimer();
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
        this.queuedSend = false;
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
            sessionPath(sessionId, "messages"),
            {approval: toDecisionBody(approval, choices, message)},
        );
        this.ensureInboxTimer();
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
            await this.api.updateSession(sessionId, {cancel: true});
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
        if (!sessionId || this.closed) {
            return;
        }
        this.stopTimers();
        const generation = ++this.generation;
        await this.recoverAfterDisconnect(
            generation, sessionId, this.pendingAssistantId,
            new Error("正在恢复会话回复"),
        );
    }

    close(): void {
        this.stopInboxTimer();
        this.closed = true;
        this.generation++;
        this.stopTimers();
        this.unsubscribeConnection?.();
        this.unsubscribeConnection = null;
        if (this.ownsChannel) {
            this.channel.close();
        }
    }

    clearError(): void {
        if (this.error === null) {
            return;
        }
        this.error = null;
        this.emit();
    }

    async refreshInbox(sessionId?: string): Promise<void> {
        await this.refreshMessagesSnapshot(sessionId ?? this.currentSessionId, false);
        this.ensureInboxTimer();
    }

    async queueOrSteer(sessionId: string, text: string,
                       fileIds: string[], modelFileIds: string[] | undefined,
                       mode: "queue" | "steer", first = false,
                       clientMessageId = defaultId()): Promise<void> {
        this.closed = false;
        this.currentSessionId = sessionId;
        this.inboxMutationSeq++;
        const mutation = this.inboxMutationSeq;
        await this.channel.open();
        for await (const frame of this.channel.stream("POST", sessionPath(sessionId, "messages"), {
            text,
            client_message_id: clientMessageId,
            ...(fileIds?.length ? {file_ids: fileIds} : {}),
            ...(modelFileIds?.length ? {model_file_ids: modelFileIds} : {}),
            delivery: mode,
            first: first === true,
        })) {
            if (this.closed || this.currentSessionId !== sessionId) {
                return;
            }
            if (frame.headers?.is_final === true) {
                const status = Number(frame.headers?.status_code ?? 200);
                if (status >= 400) {
                    throw new ChannelResponseError(
                        status, frameErrorMessage(frame.body, status),
                        frameErrorCode(frame.body));
                }
                break;
            }
            const event = parseStreamEvent(frame.body);
            if (event?.type === "message.queued" || event?.type === "inbox.changed") {
                break;
            }
        }
        if (mutation !== this.inboxMutationSeq || this.closed
                || this.currentSessionId !== sessionId) {
            return;
        }
        await this.refreshMessagesSnapshot(sessionId, false);
        this.ensureInboxTimer();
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
        let items: MessageView[];
        switch (action) {
            case "reorder":
                items = await this.api.reorderMessages(sessionId, orderedIds ?? []);
                break;
            case "to_queue":
                items = await this.api.updateMessageStatus(sessionId, itemId, "queued");
                break;
            case "steer_now":
                items = await this.api.updateMessageStatus(sessionId, itemId, "steer");
                break;
            case "remove":
            case "undo":
                items = await this.api.removeMessage(sessionId, itemId);
                break;
            default:
                throw new Error(`不支持的队列操作: ${action}`);
        }
        if (this.currentSessionId !== sessionId || this.closed
                || mutation !== this.inboxMutationSeq) {
            return undefined;
        }
        this.inbox = pendingInboxItems(items);
        if (!this.running) {
            this.messages = mergeHistory(items, this.now);
        }
        this.emit();
        this.ensureInboxTimer();
        return action === "undo" ? removed : undefined;
    }

    private reset(sessionId: string | null): number {
        this.stopTimers();
        this.stopInboxTimer();
        this.inbox = [];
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
        this.queuedSend = false;
        this.unconfirmedUserIds.clear();
        return this.generation;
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
            this.pollTimer = null;
            void this.pollState(sessionId, generation);
        }, this.pollIntervalMs);
    }

    private async pollState(sessionId: string, generation: number): Promise<void> {
        if (!this.isCurrent(sessionId, generation)) {
            return;
        }
        try {
            const state = await this.api.state(sessionId);
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            if (state.status === "RUNNING") {
                await this.refreshMessagesSnapshot(sessionId, this.reconnecting);
                if (!this.isCurrent(sessionId, generation)) {
                    return;
                }
                this.schedulePoll(sessionId, generation);
                return;
            }
            const items = await this.api.findMessages(sessionId);
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            this.applyHistoryAndState(items, state);
            this.reconnecting = false;
            this.canResume = false;
            this.emit();
            this.ensureInboxTimer();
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
        try {
            await this.channel.open();
        } catch (error) {
            await this.recoverAfterDisconnect(generation, sessionId, assistantId, error);
            return;
        }
        if (generation !== this.generation) {
            return;
        }
        try {
            await this.consumeStream(generation, assistantId, path, body);
            if (generation !== this.generation) {
                return;
            }
            if (this.queuedSend) {
                await this.applyQueuedSendResult(sessionId, generation);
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
            await this.recoverAfterDisconnect(generation, sessionId, assistantId, error);
        }
    }

    private async applyQueuedSendResult(sessionId: string, generation: number): Promise<void> {
        try {
            const [items, state] = await Promise.all([
                this.api.findMessages(sessionId),
                this.api.state(sessionId),
            ]);
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            this.applyHistoryAndState(items, state);
            this.unconfirmedUserIds.clear();
            this.emit();
        } catch {
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            this.messages = failMessage(this.messages, this.pendingAssistantId ?? "");
            this.pendingAssistantId = null;
            this.running = false;
            this.reconnecting = false;
            this.emit();
        }
        if (this.running) {
            this.schedulePoll(sessionId, generation);
        } else {
            this.ensureInboxTimer();
        }
    }

    private async recoverAfterDisconnect(generation: number,
                                         sessionId: string,
                                         assistantId: string | null,
                                         cause: unknown): Promise<void> {
        const deadline = Date.now() + this.recoveryTimeoutMs;
        this.reconnecting = true;
        this.running = true;
        this.error = null;
        this.markLastAssistantRunning();
        this.emit();

        while (this.isCurrent(sessionId, generation)) {
            try {
                await this.channel.open();
            } catch {
            }
            if (!this.isCurrent(sessionId, generation)) {
                return;
            }
            try {
                const [items, state] = await Promise.all([
                    this.api.findMessages(sessionId),
                    this.api.state(sessionId),
                ]);
                if (!this.isCurrent(sessionId, generation)) {
                    return;
                }
                this.applyHistoryAndState(items, state);
                if (state.status !== "RUNNING") {
                    this.reconnecting = false;
                    this.running = false;
                    this.canResume = false;
                    if (!this.pendingApproval) {
                        this.pendingAssistantId = null;
                    }
                }
                this.emit();
                if (state.status !== "RUNNING") {
                    this.ensureInboxTimer();
                    return;
                }
            } catch (queryError) {
                if (queryError instanceof ChannelResponseError
                        && queryError.statusCode >= 400 && queryError.statusCode < 500
                        && queryError.statusCode !== 409) {
                    this.failStream(generation, assistantId ?? "", queryError);
                    return;
                }
            }
            if (Date.now() >= deadline) {
                this.failStream(generation, assistantId ?? "",
                    cause instanceof Error ? cause : new Error("会话恢复超时"), true);
                return;
            }
            await this.waitRetry();
        }
    }

    private applyHistoryAndState(items: MessageView[], state: SessionState): void {
        this.messages = mergeHistory(items, this.now);
        this.inbox = pendingInboxItems(items);
        this.unconfirmedUserIds.clear();
        this.pendingApproval = state.pendingApproval ?? null;
        if (this.pendingApproval) {
            this.preparePendingApproval();
            this.running = false;
        } else if (state.status === "RUNNING") {
            this.running = true;
            this.markLastAssistantRunning();
        } else {
            this.running = false;
            this.pendingAssistantId = null;
        }
        if (!this.pendingApproval && state.stopReason === "ERROR"
                && this.messages.at(-1)?.role !== "error") {
            this.messages = [
                ...this.messages,
                this.newErrorMessage("上一轮回复失败，未收到模型响应。"),
            ];
        }
    }

    private async consumeStream(generation: number,
                                assistantId: string,
                                path: string,
                                body: unknown): Promise<void> {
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
                this.accept(assistantId, event);
            }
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
                this.emit();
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
            case "message.queued":
                this.queuedSend = true;
                break;
            case "inbox.changed":
                void this.refreshMessagesSnapshot(this.currentSessionId, false);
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

    private async refreshMessagesSnapshot(sessionId: string | null,
                                          includeMessages: boolean): Promise<void> {
        if (!sessionId || this.closed) {
            return;
        }
        const mutation = this.inboxMutationSeq;
        try {
            const items = includeMessages
                ? await this.api.findMessages(sessionId)
                : await this.api.findMessages(sessionId, "pending");
            if (this.currentSessionId !== sessionId || this.closed
                    || mutation !== this.inboxMutationSeq) {
                return;
            }
            const nextInbox = pendingInboxItems(items);
            const inboxChanged = !sameInbox(this.inbox, nextInbox);
            this.inbox = nextInbox;
            if (includeMessages && (this.reconnecting || !this.running)) {
                this.messages = mergeHistory(items, this.now);
            }
            if (inboxChanged || includeMessages) {
                this.emit();
            }
        } catch {
        }
        this.ensureInboxTimer();
    }

    private ensureInboxTimer(): void {
        if (this.inboxTimer !== null) {
            clearTimeout(this.inboxTimer);
            this.inboxTimer = null;
        }
        if (this.closed || !this.currentSessionId || this.running
                || !this.inbox.some(item => item.delivery === "queue")) {
            return;
        }
        const sessionId = this.currentSessionId;
        const generation = this.generation;
        this.inboxTimer = setTimeout(() => {
            this.inboxTimer = null;
            void Promise.all([
                this.api.findMessages(sessionId),
                this.api.state(sessionId),
            ]).then(([items, state]) => {
                if (!this.isCurrent(sessionId, generation)) {
                    return;
                }
                if (state.status === "RUNNING") {
                    this.running = true;
                    this.schedulePoll(sessionId, generation);
                } else {
                    this.applyHistoryAndState(items, state);
                    this.emit();
                }
                this.ensureInboxTimer();
            }).catch(() => this.ensureInboxTimer());
        }, 1500);
    }

    private stopInboxTimer(): void {
        if (this.inboxTimer !== null) {
            clearTimeout(this.inboxTimer);
            this.inboxTimer = null;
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

function errorMessage(error: unknown): string {
    return error instanceof Error ? error.message : String(error);
}

