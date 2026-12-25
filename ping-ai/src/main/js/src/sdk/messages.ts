import type {ChatMessage, ChatMessagePart, ToolCall, ToolResult, Usage} from "./types";

export function appendDelta(messages: ChatMessage[],
                            assistantId: string,
                            field: "text" | "reasoning",
                            delta: string): ChatMessage[] {
    if (!delta) {
        return messages;
    }
    return updateMessage(messages, assistantId, message => {
        const parts = message.parts ?? [];
        const last = parts.at(-1);
        const nextParts: ChatMessagePart[] = last && last.type === field
            ? [...parts.slice(0, -1), {type: field, text: last.text + delta}]
            : [...parts, {type: field, text: delta}];
        if (field === "text") {
            return {...message, text: message.text + delta, parts: nextParts};
        }
        return {...message, reasoning: message.reasoning + delta, parts: nextParts};
    });
}

export function addToolCall(messages: ChatMessage[],
                            assistantId: string,
                            tool: ToolCall): ChatMessage[] {
    return updateMessage(messages, assistantId, message => {
        const parts = message.parts ?? [];
        const index = message.tools.findIndex(item => item.id === tool.id);
        const merged = index >= 0
            ? {
                ...message.tools[index],
                ...tool,
                result: tool.result ?? message.tools[index].result,
                isError: tool.isError ?? message.tools[index].isError,
            }
            : tool;
        const tools = index >= 0
            ? message.tools.map((item, i) => i === index ? merged : item)
            : [...message.tools, merged];
        const hasPart = index >= 0 && parts.some(part =>
            part.type === "tool" && part.toolId === tool.id);
        return {
            ...message,
            tools,
            parts: hasPart ? parts : [...parts, {type: "tool", toolId: tool.id}],
        };
    });
}

export function applyToolResult(messages: ChatMessage[],
                                 assistantId: string,
                                 result: ToolResult): ChatMessage[] {
    return updateMessage(messages, assistantId, message => ({
        ...message,
        tools: message.tools.map(tool =>
            tool.id === result.id
                ? {...tool, result: result.result, isError: result.isError}
                : tool),
    }));
}

export function addUsage(messages: ChatMessage[],
                         assistantId: string,
                         usage: Usage): ChatMessage[] {
    return updateMessage(messages, assistantId, message => ({
        ...message,
        usage: mergeUsage(message.usage, usage),
    }));
}

export function completeMessage(messages: ChatMessage[],
                                assistantId: string,
                                reason: string,
                                usage?: Usage,
                                completedAt?: Date): ChatMessage[] {
    return updateMessage(messages, assistantId, message => ({
        ...message,
        status: reason === "stop" ? "complete" : "incomplete",
        usage: usage ? mergeUsage(message.usage, usage) : message.usage,
        durationMs: completedAt
            ? Math.max(0, completedAt.getTime() - message.createdAt.getTime())
            : message.durationMs,
    }));
}

export function failMessage(messages: ChatMessage[],
                            assistantId: string): ChatMessage[] {
    const target = messages.find(message => message.id === assistantId);
    if (!target) {
        return messages;
    }
    if (!target.text && !target.reasoning && target.tools.length === 0
        && (target.parts?.length ?? 0) === 0) {
        return messages.filter(message => message.id !== assistantId);
    }
    return updateMessage(messages, assistantId, message => ({
        ...message,
        status: "incomplete",
    }));
}

export function updateMessage(messages: ChatMessage[],
                              id: string,
                              change: (message: ChatMessage) => ChatMessage): ChatMessage[] {
    return messages.map(message => message.id === id ? change(message) : message);
}

export function mergeUsage(current: Usage | undefined, delta: Usage): Usage {
    return {
        promptTokens: sum(current?.promptTokens, delta.promptTokens),
        completionTokens: sum(current?.completionTokens, delta.completionTokens),
        totalTokens: sum(current?.totalTokens, delta.totalTokens),
    };
}

function sum(base?: number, delta?: number): number | undefined {
    if (delta === undefined) {
        return base;
    }
    return (base ?? 0) + delta;
}
