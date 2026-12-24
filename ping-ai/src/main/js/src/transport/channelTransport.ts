import { ChannelWebSocketHandler } from "../../../ts/channel-client";
import type { ThreadMessageLike } from "@assistant-ui/react";

export type ToolCallView = {
    id: string;
    name: string;
    arguments: string;
};

export type UsageView = {
    prompt_tokens?: number;
    completion_tokens?: number;
    total_tokens?: number;
};

export type ChatMsg = {
    id: string;
    role: "user" | "assistant";
    text: string;
    reasoning: string;
    tools: ToolCallView[];
    usage?: UsageView;
    status: "running" | "complete" | "incomplete";
    createdAt: Date;
};

export type PendingApproval = {
    question_id: string;
    tool_calls: Array<{
        key: string;
        name: string;
        arguments: string;
        awaiting_decision: boolean;
    }>;
};

type SessionState = {
    status: string;
    stop_reason?: string | null;
    pending_approval?: PendingApproval | null;
};

export type ChatSnapshot = {
    messages: ChatMsg[];
    running: boolean;
    error: string | null;
    pendingApproval: PendingApproval | null;
};

type HistoryMessage = {
    type: string;
    text: string;
    reasoning?: string;
    interrupted?: boolean;
    tool_calls?: Array<{
        id?: string;
        name?: string;
        arguments?: string;
    }>;
};

type AgentEvent = {
    type: string;
    payload?: Record<string, unknown>;
};

export function toThreadMessage(message: ChatMsg): ThreadMessageLike {
    if (message.role === "user") {
        return {
            role: "user",
            id: message.id,
            content: [{type: "text", text: message.text}],
            createdAt: message.createdAt,
        };
    }

    const content: any[] = [];
    if (message.reasoning) {
        content.push({type: "reasoning", text: message.reasoning});
    }
    if (message.text) {
        content.push({type: "text", text: message.text});
    }
    for (const tool of message.tools) {
        content.push({
            type: "tool-call",
            toolCallId: tool.id,
            toolName: tool.name,
            args: safeArgs(tool.arguments),
            argsText: tool.arguments,
        });
    }
    if (content.length === 0) {
        content.push({type: "text", text: ""});
    }

    return {
        role: "assistant",
        id: message.id,
        content,
        status: message.status === "running"
            ? {type: "running"}
            : message.status === "incomplete"
                ? {type: "incomplete", reason: "other"}
                : {type: "complete", reason: "stop"},
        createdAt: message.createdAt,
    };
}

export class ChatStore {

    private readonly channel: ChannelWebSocketHandler;
    private messages: ChatMsg[] = [];
    private running = false;
    private error: string | null = null;
    private generation = 0;
    private currentSessionId: string | null = null;
    private pendingApproval: PendingApproval | null = null;
    private pendingAssistantId: string | null = null;
    private pollTimer: number | null = null;
    private snapshot: ChatSnapshot = this.build();
    private readonly listeners = new Set<() => void>();

    constructor(wsUrl: string) {
        this.channel = new ChannelWebSocketHandler(wsUrl);
    }

    subscribe = (listener: () => void): (() => void) => {
        this.listeners.add(listener);
        return () => this.listeners.delete(listener);
    };

    getSnapshot = (): ChatSnapshot => this.snapshot;

    async load(sessionId: string): Promise<void> {
        this.stopPolling();
        const generation = ++this.generation;
        this.currentSessionId = sessionId;
        this.messages = [];
        this.running = false;
        this.error = null;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        this.emit();

        const items = await api<HistoryMessage[]>(
            `/v1/ai/sessions/${sessionId}/messages`);
        const state = await api<SessionState>(
            `/v1/ai/sessions/${sessionId}/state`);
        if (generation !== this.generation) {
            return;
        }

        const merged: ChatMsg[] = [];
        let pendingReasoning = "";
        let pendingTools: ToolCallView[] = [];
        let index = 0;

        for (const item of items) {
            if (item.type === "user") {
                merged.push({
                    id: `history-${index++}`,
                    role: "user",
                    text: item.text ?? "",
                    reasoning: "",
                    tools: [],
                    status: "complete",
                    createdAt: new Date(),
                });
                pendingReasoning = "";
                pendingTools = [];
                continue;
            }
            if (item.type !== "assistant") {
                continue;
            }

            const reasoning = item.reasoning ?? "";
            const tools = (item.tool_calls ?? []).map((tool, toolIndex) => ({
                id: tool.id ?? `history-tool-${toolIndex}`,
                name: tool.name ?? "unknown",
                arguments: tool.arguments ?? "{}",
            }));

            if (!item.text && (reasoning || tools.length > 0)) {
                pendingReasoning += reasoning;
                pendingTools.push(...tools);
                continue;
            }

            merged.push({
                id: `history-${index++}`,
                role: "assistant",
                text: item.text ?? "",
                reasoning: pendingReasoning + reasoning,
                tools: [...pendingTools, ...tools],
                status: item.interrupted ? "incomplete" : "complete",
                createdAt: new Date(),
            });
            pendingReasoning = "";
            pendingTools = [];
        }

        if (pendingReasoning || pendingTools.length > 0) {
            merged.push({
                id: `history-${index}`,
                role: "assistant",
                text: "",
                reasoning: pendingReasoning,
                tools: pendingTools,
                status: "incomplete",
                createdAt: new Date(),
            });
        }

        this.messages = merged;
        this.pendingApproval = state.pending_approval ?? null;
        if (this.pendingApproval) {
            const last = this.messages.at(-1);
            if (last?.role === "assistant") {
                last.status = "running";
                this.pendingAssistantId = last.id;
            } else {
                const assistant: ChatMsg = {
                    id: crypto.randomUUID(),
                    role: "assistant",
                    text: "",
                    reasoning: "",
                    tools: [],
                    status: "running",
                    createdAt: new Date(),
                };
                this.messages.push(assistant);
                this.pendingAssistantId = assistant.id;
            }
        } else if (state.status === "RUNNING") {
            this.running = true;
            const last = this.messages.at(-1);
            if (last?.role === "assistant") {
                last.status = "running";
            }
            this.schedulePoll(sessionId, generation);
        }
        this.emit();
    }

    clear(): void {
        this.stopPolling();
        this.generation++;
        this.currentSessionId = null;
        this.messages = [];
        this.running = false;
        this.error = null;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        this.emit();
    }

    async send(sessionId: string, text: string): Promise<void> {
        this.stopPolling();
        const generation = ++this.generation;
        this.currentSessionId = sessionId;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        this.messages = this.messages.map(message =>
            message.role === "assistant" && message.status === "running"
                ? {...message, status: "incomplete"} : message);
        const user: ChatMsg = {
            id: crypto.randomUUID(),
            role: "user",
            text,
            reasoning: "",
            tools: [],
            status: "complete",
            createdAt: new Date(),
        };
        const assistant: ChatMsg = {
            id: crypto.randomUUID(),
            role: "assistant",
            text: "",
            reasoning: "",
            tools: [],
            status: "running",
            createdAt: new Date(),
        };
        this.messages = [...this.messages, user, assistant];
        this.pendingAssistantId = assistant.id;
        this.running = true;
        this.error = null;
        this.emit();

        await this.streamInto(generation, assistant.id,
            `/v1/ai/sessions/${sessionId}/messages`, {text});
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
        const decisions = approval.tool_calls.map(call => {
            const approved = call.awaiting_decision
                ? choices[call.key] ?? true : true;
            return {
                tool_call_id: call.key,
                approved,
                message: call.awaiting_decision && !approved ? message : "",
            };
        });
        this.emit();
        await this.streamInto(generation, assistantId,
            `/v1/ai/sessions/${sessionId}/decisions`, {
                question_id: approval.question_id,
                decisions,
            });
    }

    async cancel(): Promise<void> {
        const sessionId = this.currentSessionId;
        this.stopPolling();
        this.generation++;
        this.running = false;
        this.pendingApproval = null;
        this.pendingAssistantId = null;
        if (sessionId) {
            try {
                await this.channel.open();
                await this.channel.requester().request(
                    "POST", `/v1/ai/sessions/${sessionId}/cancel`, {});
            } catch (error) {
                this.error = error instanceof Error ? error.message : String(error);
            }
        }
        const last = this.messages.at(-1);
        if (last?.role === "assistant" && last.status === "running") {
            this.update(last.id, message => ({...message, status: "incomplete"}));
        }
        this.emit();
    }

    dispose(): void {
        this.stopPolling();
        this.channel.close();
    }

    private stopPolling(): void {
        if (this.pollTimer !== null) {
            window.clearTimeout(this.pollTimer);
            this.pollTimer = null;
        }
    }

    private schedulePoll(sessionId: string, generation: number): void {
        this.stopPolling();
        this.pollTimer = window.setTimeout(() => {
            void this.pollState(sessionId, generation);
        }, 2000);
    }

    private async pollState(sessionId: string, generation: number): Promise<void> {
        this.pollTimer = null;
        if (generation !== this.generation || this.currentSessionId !== sessionId) {
            return;
        }
        try {
            const state = await api<SessionState>(
                `/v1/ai/sessions/${sessionId}/state`);
            if (generation !== this.generation || this.currentSessionId !== sessionId) {
                return;
            }
            if (state.status === "RUNNING") {
                this.schedulePoll(sessionId, generation);
                return;
            }
            await this.load(sessionId);
        } catch (error) {
            if (generation !== this.generation) {
                return;
            }
            this.running = false;
            this.error = error instanceof Error ? error.message : String(error);
            this.emit();
        }
    }

    private async streamInto(generation: number, assistantId: string,
                             path: string, body: unknown): Promise<void> {
        try {
            await this.channel.open();
            for await (const frame of this.channel.requester().stream("POST", path, body)) {
                if (generation !== this.generation) {
                    return;
                }
                if (frame.headers?.is_final === true) {
                    break;
                }
                const event = frame.body as AgentEvent | null;
                if (!event || typeof event.type !== "string") {
                    continue;
                }
                this.accept(assistantId, event);
            }
            if (generation !== this.generation) {
                return;
            }
            if (!this.pendingApproval) {
                this.update(assistantId, message => message.status === "running"
                    ? {...message, status: "complete"} : message);
                this.pendingAssistantId = null;
            }
            this.running = false;
            this.emit();
        } catch (error) {
            if (generation !== this.generation) {
                return;
            }
            this.update(assistantId,
                message => ({...message, status: "incomplete"}));
            this.running = false;
            this.pendingApproval = null;
            this.pendingAssistantId = null;
            this.error = error instanceof Error ? error.message : String(error);
            this.emit();
        }
    }

    private accept(assistantId: string, event: AgentEvent): void {
        const payload = event.payload ?? {};
        switch (event.type) {
            case "llm.text.delta":
                this.appendText(assistantId, "text", stringField(payload, "text"));
                break;
            case "llm.reasoning.delta":
                this.appendText(assistantId, "reasoning", stringField(payload, "text"));
                break;
            case "llm.tool_call":
                this.addToolCall(assistantId, payload);
                break;
            case "llm.usage":
                this.addUsage(assistantId, payload);
                break;
            case "llm.approval_required":
                this.pendingApproval = parsePendingApproval(payload);
                if (this.pendingApproval) {
                    this.pendingAssistantId = assistantId;
                }
                break;
            case "llm.done":
                this.complete(assistantId, payload);
                break;
            case "llm.error":
                this.error = stringField(payload, "message") ?? "Agent 执行失败";
                this.update(assistantId, message => ({...message, status: "incomplete"}));
                break;
            default:
                break;
        }
    }

    private appendText(assistantId: string, field: "text" | "reasoning", delta?: string): void {
        if (!delta) {
            return;
        }
        this.update(assistantId, message => ({
            ...message,
            [field]: message[field] + delta,
        }));
    }

    private addToolCall(assistantId: string, payload: Record<string, unknown>): void {
        const id = stringField(payload, "id");
        const name = stringField(payload, "name");
        if (!id || !name) {
            return;
        }
        const tool: ToolCallView = {
            id,
            name,
            arguments: stringField(payload, "arguments") ?? "{}",
        };
        this.update(assistantId, message => ({
            ...message,
            tools: [
                ...message.tools.filter(item => item.id !== id),
                tool,
            ],
        }));
    }

    private addUsage(assistantId: string, payload: Record<string, unknown>): void {
        const usage = parseUsage(payload);
        if (!usage) {
            return;
        }
        this.update(assistantId, message => ({
            ...message,
            usage: {
                prompt_tokens: (message.usage?.prompt_tokens ?? 0) + (usage.prompt_tokens ?? 0),
                completion_tokens: (message.usage?.completion_tokens ?? 0)
                    + (usage.completion_tokens ?? 0),
                total_tokens: (message.usage?.total_tokens ?? 0) + (usage.total_tokens ?? 0),
            },
        }));
    }

    private complete(assistantId: string, payload: Record<string, unknown>): void {
        const reason = stringField(payload, "reason") ?? "stop";
        const usage = parseUsage(payload.usage);
        this.update(assistantId, message => ({
            ...message,
            status: reason === "stop" ? "complete" : "incomplete",
            usage: usage ?? message.usage,
        }));
    }

    private update(id: string, change: (message: ChatMsg) => ChatMsg): void {
        this.messages = this.messages.map(
            message => message.id === id ? change(message) : message);
        this.emit();
    }

    private emit(): void {
        this.snapshot = this.build();
        this.listeners.forEach(listener => listener());
    }

    private build(): ChatSnapshot {
        return {
            messages: this.messages,
            running: this.running,
            error: this.error,
            pendingApproval: this.pendingApproval,
        };
    }
}

function parsePendingApproval(payload: Record<string, unknown>): PendingApproval | null {
    const questionId = stringField(payload, "question_id");
    const rawCalls = payload["tool_calls"];
    if (!questionId || !Array.isArray(rawCalls)) {
        return null;
    }
    const toolCalls = rawCalls
        .map(item => {
            const call = (item ?? {}) as Record<string, unknown>;
            return {
                key: stringField(call, "key") ?? "",
                name: stringField(call, "name") ?? "unknown",
                arguments: stringField(call, "arguments") ?? "{}",
                awaiting_decision: call["awaiting_decision"] !== false,
            };
        })
        .filter(call => call.key);
    return {question_id: questionId, tool_calls: toolCalls};
}

function stringField(payload: Record<string, unknown>, key: string): string | undefined {
    const value = payload[key];
    return typeof value === "string" ? value : undefined;
}

function parseUsage(value: unknown): UsageView | undefined {
    if (!value || typeof value !== "object") {
        return undefined;
    }
    const usage = value as Record<string, unknown>;
    const prompt = numberValue(usage.prompt_tokens);
    const completion = numberValue(usage.completion_tokens);
    const total = numberValue(usage.total_tokens);
    if (prompt === undefined && completion === undefined && total === undefined) {
        return undefined;
    }
    return {
        prompt_tokens: prompt,
        completion_tokens: completion,
        total_tokens: total,
    };
}

function numberValue(value: unknown): number | undefined {
    return typeof value === "number" ? value : undefined;
}

export async function api<T>(path: string, init?: RequestInit): Promise<T> {
    const response = await fetch(path, {
        ...init,
        headers: {
            "Content-Type": "application/json",
            ...(init?.headers ?? {}),
        },
    });
    if (!response.ok) {
        const text = await response.text();
        throw new Error(text || `${response.status} ${response.statusText}`);
    }
    if (response.status === 204) {
        return undefined as T;
    }
    return await response.json() as T;
}

function safeArgs(argumentsText: string): unknown {
    try {
        return JSON.parse(argumentsText);
    } catch {
        return {};
    }
}
