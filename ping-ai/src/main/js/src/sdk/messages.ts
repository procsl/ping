import type {ChatMessage, ToolCall, Usage} from "./types";

export function appendDelta(messages: ChatMessage[],
                            assistantId: string,
                            field: "text" | "reasoning",
                            delta: string): ChatMessage[] {
    if (!delta) {
        return messages;
    }
    return updateMessage(messages, assistantId, message => ({
        ...message,
        [field]: message[field] + delta,
    }));
}

export function addToolCall(messages: ChatMessage[],
                            assistantId: string,
                            tool: ToolCall): ChatMessage[] {
    return updateMessage(messages, assistantId, message => ({
        ...message,
        tools: [
            ...message.tools.filter(item => item.id !== tool.id),
            tool,
        ],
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
                                usage?: Usage): ChatMessage[] {
    return updateMessage(messages, assistantId, message => ({
        ...message,
        status: reason === "stop" ? "complete" : "incomplete",
        usage: usage ? mergeUsage(message.usage, usage) : message.usage,
    }));
}

export function markMessageIncomplete(messages: ChatMessage[],
                                      assistantId: string): ChatMessage[] {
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

function mergeUsage(current: Usage | undefined, delta: Usage): Usage {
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
