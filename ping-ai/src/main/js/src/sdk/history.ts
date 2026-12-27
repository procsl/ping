import {mergeUsage} from "./messages";
import type {
    ChatMessage,
    ChatMessagePart,
    MessagePartView,
    MessageView,
    ToolCall,
    ToolResultView,
    Usage,
} from "./types";

export function mergeHistory(items: MessageView[], now: () => Date): ChatMessage[] {
    const messages: ChatMessage[] = [];
    let currentAssistant: ChatMessage | null = null;
    let turnStartMs: number | null = null;
    let lastEventMs: number | null = null;
    let pendingUsage: Usage | undefined;

    const stampDuration = () => {
        if (currentAssistant && turnStartMs !== null && lastEventMs !== null) {
            currentAssistant.durationMs = Math.max(0, lastEventMs - turnStartMs);
        }
    };

    const touchEvent = (value: string | undefined) => {
        const time = validTime(value);
        if (time === null) {
            return;
        }
        if (turnStartMs === null) {
            turnStartMs = time;
        }
        lastEventMs = lastEventMs === null ? time : Math.max(lastEventMs, time);
        stampDuration();
    };
    let messageIndex = 0;
    let toolIndex = 0;

    const applyPendingUsage = () => {
        if (!pendingUsage) {
            return;
        }
        const target: ChatMessage | null = currentAssistant;
        if (target) {
            target.usage = mergeUsage(target.usage, pendingUsage);
        }
        pendingUsage = undefined;
    };

    for (const item of items) {
        if (item.deliveryStatus != null) {
            continue;
        }
        if (item.type === "user") {
            applyPendingUsage();
            stampDuration();
            currentAssistant = null;
            lastEventMs = null;
            const userMessage = userHistoryMessage(item, messageIndex++, now);
            turnStartMs = userMessage.createdAt.getTime();
            messages.push(userMessage);
            continue;
        }
        if (item.type === "usage") {
            if (item.usage) {
                pendingUsage = mergeUsage(pendingUsage, item.usage);
                if (currentAssistant) {
                    applyPendingUsage();
                    touchEvent(item.createdAt);
                }
            }
            continue;
        }
        if (item.type === "assistant") {
            if (!currentAssistant) {
                lastEventMs = null;
                currentAssistant = {
                    id: messageId(item, messageIndex++),
                    role: "assistant",
                    text: "",
                    reasoning: "",
                    tools: [],
                    parts: [],
                    status: item.interrupted ? "incomplete" : "complete",
                    createdAt: messageDate(item.createdAt, now),
                    usage: pendingUsage,
                };
                pendingUsage = undefined;
                messages.push(currentAssistant);
            }
            appendAssistantParts(currentAssistant, item, () => `history-tool-${toolIndex++}`);
            touchEvent(item.createdAt);
            continue;
        }
        if (item.type === "tool") {
            const target: ChatMessage | null = currentAssistant ?? lastAssistant(messages);
            if (target) {
                attachToolResults(target, item.toolResults ?? []);
                if (target === currentAssistant) {
                    touchEvent(item.createdAt);
                }
            }
            continue;
        }
        if (item.type === "error") {
            applyPendingUsage();
            stampDuration();
            messages.push(errorHistoryMessage(item, messageIndex++, now));
            currentAssistant = null;
        }
    }
    applyPendingUsage();
    stampDuration();
    return messages;
}

function userHistoryMessage(item: MessageView,
                            index: number,
                            now: () => Date): ChatMessage {
    const text = item.text ?? "";
    return {
        id: messageId(item, index),
        role: "user",
        text,
        reasoning: "",
        tools: [],
        parts: text ? [{type: "text", text}] : [],
        attachments: item.attachments,
        status: "complete",
        createdAt: messageDate(item.createdAt, now),
    };
}

function appendAssistantParts(message: ChatMessage,
                              item: MessageView,
                              nextToolId: () => string): void {
    const parts = item.parts && item.parts.length > 0
        ? item.parts : legacyParts(item);
    for (const part of parts) {
        if (part.type === "text") {
            if (!part.text) {
                continue;
            }
            appendOrderedPart(message, {type: "text", text: part.text});
            message.text += part.text;
        } else if (part.type === "reasoning") {
            if (!part.text) {
                continue;
            }
            appendOrderedPart(message, {type: "reasoning", text: part.text});
            message.reasoning += part.text;
        } else if (part.type === "tool_call") {
            const tool: ToolCall = {
                id: part.id && part.id.length > 0 ? part.id : nextToolId(),
                name: part.name ?? "unknown",
                arguments: part.arguments ?? "{}",
            };
            message.tools.push(tool);
            message.parts.push({type: "tool", toolId: tool.id});
        }
    }
    if (item.interrupted) {
        message.status = "incomplete";
    }
}

function legacyParts(item: MessageView): MessagePartView[] {
    const parts: MessagePartView[] = [];
    if (item.reasoning) {
        parts.push({type: "reasoning", text: item.reasoning});
    }
    for (const tool of item.toolCalls ?? []) {
        parts.push({
            type: "tool_call",
            id: tool.id,
            name: tool.name,
            arguments: tool.arguments,
        });
    }
    if (item.text) {
        parts.push({type: "text", text: item.text});
    }
    return parts;
}

function appendOrderedPart(message: ChatMessage, part: ChatMessagePart): void {
    const last = message.parts.at(-1);
    if ((part.type === "text" || part.type === "reasoning")
        && last && last.type === part.type) {
        message.parts[message.parts.length - 1] = {
            type: part.type,
            text: last.text + part.text,
        };
        return;
    }
    message.parts.push(part);
}

function lastAssistant(messages: ChatMessage[]): ChatMessage | null {
    for (let index = messages.length - 1; index >= 0; index--) {
        if (messages[index].role === "assistant") {
            return messages[index];
        }
    }
    return null;
}

function errorHistoryMessage(item: MessageView,
                             index: number,
                             now: () => Date): ChatMessage {
    return {
        id: messageId(item, index),
        role: "error",
        text: item.text || "模型执行失败",
        reasoning: "",
        tools: [],
        parts: [],
        status: "incomplete",
        createdAt: messageDate(item.createdAt, now),
    };
}

function attachToolResults(message: ChatMessage, results: ToolResultView[]): void {
    const matched = new Set<ToolCall>();
    for (const result of results) {
        const tool = message.tools.find(item =>
            !matched.has(item) && Boolean(item.id) && Boolean(result.id) && item.id === result.id)
            ?? message.tools.find(item => !matched.has(item) && item.name === result.name);
        if (tool) {
            matched.add(tool);
            applyToolResultToCall(tool, result);
        }
    }
}

function applyToolResultToCall(tool: ToolCall, result: ToolResultView): void {
    if (result.result !== undefined) {
        tool.result = result.result;
    }
    if (result.isError !== undefined) {
        tool.isError = result.isError;
    }
}

function messageId(item: MessageView, index: number): string {
    return item.id ?? `history-${index}`;
}

function messageDate(value: string | undefined, now: () => Date): Date {
    if (!value) {
        return now();
    }
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? now() : date;
}

function validTime(value: string | undefined): number | null {
    if (!value) {
        return null;
    }
    const time = new Date(value).getTime();
    return Number.isNaN(time) ? null : time;
}
