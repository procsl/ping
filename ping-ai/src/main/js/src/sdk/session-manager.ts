import type {Channel} from "./channel";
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
import type {
    ApprovalToolCall,
    ChatMessage,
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
    idGenerator?: () => string;
    now?: () => Date;
}

export class SessionManager {

    private readonly api: SessionApi;
    private readonly channel: Channel;
    private readonly pollIntervalMs: number;
    private readonly idGenerator: () => string;
    private readonly now: () => Date;
    private messages: ChatMessage[] = [];
    private running = false;
    private error: string | null = null;
    private generation = 0;
    private currentSessionId: string | null = null;
    private pendingApproval: PendingApproval | null = null;
    private pendingAssistantId: string | null = null;
    private pollTimer: ReturnType<typeof setTimeout> | null = null;
    private snapshot: SessionSnapshot;
    private readonly listeners = new Set<() => void>();

    constructor(options: SessionManagerOptions) {
        this.api = options.api;
        this.channel = options.channel;
        this.pollIntervalMs = options.pollIntervalMs ?? 2000;
        this.idGenerator = options.idGenerator ?? defaultId;
        this.now = options.now ?? (() => new Date());
        this.snapshot = this.build();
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
        this.emit();
        const items = await this.api.findMessages(sessionId);
        const state = await this.api.state(sessionId);
        if (generation !== this.generation) {
            return;
        }
        this.messages = mergeHistory(items, this.now);
        this.applyLoadedState(sessionId, state, generation);
        if (state.stopReason === "ERROR" && this.messages.at(-1)?.role !== "error") {
            this.messages = [
                ...this.messages,
                this.newErrorMessage("上一轮回复失败，未收到模型响应。"),
            ];
        }
        this.emit();
    }

    clearSession(): void {
        this.reset(null);
        this.emit();
    }

    async chat(sessionId: string, text: string): Promise<void> {
        this.stopPolling();
        const generation = ++this.generation;
        this.currentSessionId = sessionId;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        this.messages = this.messages.map(message =>
            message.role === "assistant" && message.status === "running"
                ? {...message, status: "incomplete"} : message);
        const assistant = this.newAssistantMessage();
        this.messages = [...this.messages, this.newUserMessage(text), assistant];
        this.pendingAssistantId = assistant.id;
        this.running = true;
        this.error = null;
        this.emit();
        await this.streamInto(
            generation,
            assistant.id,
            sessionPath(sessionId, "messages"),
            {text},
        );
    }

    async decide(choices: Record<string, boolean>, message = ""): Promise<void> {
        const sessionId = this.currentSessionId;
        const approval = this.pendingApproval;
        const assistantId = this.pendingAssistantId;
        if (!sessionId || !approval || !assistantId) {
            return;
        }
        this.stopPolling();
        const generation = ++this.generation;
        this.pendingApproval = null;
        this.running = true;
        this.error = null;
        this.emit();
        await this.streamInto(
            generation,
            assistantId,
            sessionPath(sessionId, "decisions"),
            toDecisionBody(approval, choices, message),
        );
    }

    async cancel(): Promise<void> {
        const sessionId = this.currentSessionId;
        this.stopPolling();
        this.generation++;
        this.running = false;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        if (sessionId) {
            await this.requestCancel(sessionId);
        }
        this.markLastAssistantIncomplete();
        this.emit();
    }

    close(): void {
        this.stopPolling();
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
        this.stopPolling();
        this.generation++;
        this.currentSessionId = sessionId;
        this.messages = [];
        this.running = false;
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

    private newUserMessage(text: string): ChatMessage {
        return {
            id: this.idGenerator(),
            role: "user",
            text,
            reasoning: "",
            tools: [],
            parts: [{type: "text", text}],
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

    private stopPolling(): void {
        if (this.pollTimer !== null) {
            clearTimeout(this.pollTimer);
            this.pollTimer = null;
        }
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
        return generation === this.generation && this.currentSessionId === sessionId;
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
                             assistantId: string,
                             path: string,
                             body: unknown): Promise<void> {
        try {
            await this.channel.open();
            if (!await this.consumeStream(generation, assistantId, path, body)) {
                return;
            }
            if (generation !== this.generation) {
                return;
            }
            this.finishStream(assistantId);
            this.running = false;
            this.emit();
        } catch (error) {
            this.failStream(generation, assistantId, error);
        }
    }

    private async consumeStream(generation: number,
                                assistantId: string,
                                path: string,
                                body: unknown): Promise<boolean> {
        for await (const frame of this.channel.stream("POST", path, body)) {
            if (generation !== this.generation) {
                return false;
            }
            if (frame.headers?.is_final === true) {
                return true;
            }
            const event = parseStreamEvent(frame.body);
            if (event) {
                this.accept(assistantId, event);
            }
        }
        return true;
    }

    private finishStream(assistantId: string): void {
        if (this.pendingApproval) {
            return;
        }
        this.messages = updateMessage(this.messages, assistantId, message =>
            message.status === "running" ? {...message, status: "complete"} : message);
        this.pendingAssistantId = null;
    }

    private failStream(generation: number, assistantId: string, error: unknown): void {
        if (generation !== this.generation) {
            return;
        }
        this.messages = [
            ...failMessage(this.messages, assistantId),
            this.newErrorMessage(errorMessage(error)),
        ];
        this.running = false;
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
                    this.messages, assistantId, event.reason, event.usage));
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
            running: this.running,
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

function defaultId(): string {
    if (typeof crypto !== "undefined" && "randomUUID" in crypto) {
        return crypto.randomUUID();
    }
    return `${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

function errorMessage(error: unknown): string {
    return error instanceof Error ? error.message : String(error);
}
