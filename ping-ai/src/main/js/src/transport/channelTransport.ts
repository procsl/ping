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

export type ChatSnapshot = {
    messages: ChatMsg[];
    running: boolean;
    error: string | null;
};

type HistoryMessage = {
    type: string;
    text: string;
    reasoning?: string;
    tool_calls?: Array<{
        id?: string;
        name?: string;
        arguments?: string;
    }>;
};

type AgentEvent = {
    type?: string;
    content?: string;
    reasoning?: string;
    result?: {
        content?: string;
        reasoning?: string;
        toolCalls?: Array<{
            id?: string;
            name?: string;
            arguments?: string;
        }>;
        usage?: {
            promptTokens?: number;
            completionTokens?: number;
            totalTokens?: number;
        };
    };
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
    private snapshot: ChatSnapshot = this.build();
    private readonly listeners = new Set<() => void>();

    constructor(wsUrl: string) {
        this.channel = new ChannelWebSocketHandler(wsUrl);
        this.channel.on("POST", "/v1/ai/client/approvals", async request => {
            const body = (request.body ?? {}) as {
                tool_call_id?: string;
                name?: string;
                arguments?: string;
            };
            const approved = window.confirm(
                `执行工具 ${body.name ?? "unknown"}?\n${body.arguments ?? ""}`);
            if (!approved) {
                const message = window.prompt("拒绝原因（可选）", "") ?? "";
                return {action: "deny", message};
            }
            return {action: "approve", message: ""};
        });
    }

    subscribe = (listener: () => void): (() => void) => {
        this.listeners.add(listener);
        return () => this.listeners.delete(listener);
    };

    getSnapshot = (): ChatSnapshot => this.snapshot;

    async load(sessionId: string): Promise<void> {
        this.generation++;
        this.messages = [];
        this.running = false;
        this.error = null;
        this.emit();

        const items = await api<HistoryMessage[]>(
            `/v1/ai/sessions/${sessionId}/messages`);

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
                status: "complete",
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
        this.emit();
    }

    clear(): void {
        this.generation++;
        this.messages = [];
        this.running = false;
        this.error = null;
        this.emit();
    }

    async send(sessionId: string, text: string): Promise<void> {
        const generation = ++this.generation;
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
        this.running = true;
        this.error = null;
        this.emit();

        try {
            await this.channel.open();
            for await (const frame of this.channel.requester().stream(
                "POST", `/v1/ai/sessions/${sessionId}/messages`, {text})) {
                if (generation !== this.generation) {
                    return;
                }
                const event = frame.body as AgentEvent | null;
                if (event?.type === "content" && event.content) {
                    this.update(assistant.id,
                        message => ({...message, text: message.text + event.content}));
                } else if (event?.type === "reasoning" && event.reasoning) {
                    this.update(assistant.id,
                        message => ({...message, reasoning: message.reasoning + event.reasoning}));
                } else if (event?.type === "done") {
                    this.complete(assistant.id, event);
                }
                if (frame.headers?.is_final === true) {
                    break;
                }
            }
            if (generation === this.generation) {
                this.update(assistant.id, message => message.status === "running"
                    ? {...message, status: "complete"} : message);
                this.running = false;
                this.emit();
            }
        } catch (error) {
            if (generation !== this.generation) {
                return;
            }
            this.update(assistant.id,
                message => ({...message, status: "incomplete"}));
            this.running = false;
            this.error = error instanceof Error ? error.message : String(error);
            this.emit();
        }
    }

    cancel(): void {
        this.generation++;
        this.running = false;
        const last = this.messages.at(-1);
        if (last?.role === "assistant" && last.status === "running") {
            this.update(last.id, message => ({...message, status: "incomplete"}));
        }
        this.emit();
    }

    dispose(): void {
        this.channel.close();
    }

    private complete(assistantId: string, event: AgentEvent): void {
        const result = event.result;
        this.update(assistantId, message => ({
            ...message,
            text: result?.content ?? message.text,
            reasoning: result?.reasoning ?? message.reasoning,
            tools: (result?.toolCalls ?? []).map((tool, index) => ({
                id: tool.id ?? `tool-${index}`,
                name: tool.name ?? "unknown",
                arguments: tool.arguments ?? "{}",
            })),
            usage: result?.usage ? {
                prompt_tokens: result.usage.promptTokens,
                completion_tokens: result.usage.completionTokens,
                total_tokens: result.usage.totalTokens,
            } : undefined,
            status: "complete",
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
        };
    }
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
