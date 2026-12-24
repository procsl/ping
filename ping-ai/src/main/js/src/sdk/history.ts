import {mergeUsage} from "./messages";
import type {ChatMessage, MessageView, ToolCall, ToolResultView, Usage} from "./types";

type PendingHistory = {
    reasoning: string;
    tools: ToolCall[];
};

export function mergeHistory(items: MessageView[], now: () => Date): ChatMessage[] {
    const messages: ChatMessage[] = [];
    const pending: PendingHistory = {reasoning: "", tools: []};
    let index = 0;
    let turnUsage: Usage | undefined;
    let lastAssistantIndex = -1;

    const flushUsage = () => {
        if (turnUsage && lastAssistantIndex >= 0
            && messages[lastAssistantIndex]?.role === "assistant") {
            messages[lastAssistantIndex] = {
                ...messages[lastAssistantIndex],
                usage: turnUsage,
            };
        }
        turnUsage = undefined;
    };

    for (const item of items) {
        if (item.type === "user") {
            flushUsage();
            lastAssistantIndex = -1;
            messages.push(userHistoryMessage(item, index++, now));
            resetPending(pending);
            continue;
        }
        if (item.type === "usage") {
            if (item.usage) {
                turnUsage = mergeUsage(turnUsage, item.usage);
            }
            continue;
        }
        if (item.type === "assistant") {
            const before = index;
            index = appendAssistant(messages, item, pending, index, now);
            if (index > before) {
                lastAssistantIndex = messages.length - 1;
            }
            continue;
        }
        if (item.type === "tool") {
            attachToolResults(messages, pending, item.toolResults ?? []);
            continue;
        }
        if (item.type === "error") {
            const before = index;
            index = appendPending(messages, pending, index, now);
            if (index > before) {
                lastAssistantIndex = messages.length - 1;
            }
            messages.push(errorHistoryMessage(item, index++, now));
        }
    }
    const before = index;
    index = appendPending(messages, pending, index, now);
    if (index > before) {
        lastAssistantIndex = messages.length - 1;
    }
    flushUsage();
    return messages;
}

function userHistoryMessage(item: MessageView,
                            index: number,
                            now: () => Date): ChatMessage {
    return {
        id: messageId(item, index),
        role: "user",
        text: item.text ?? "",
        reasoning: "",
        tools: [],
        status: "complete",
        createdAt: messageDate(item.createdAt, now),
    };
}

function appendAssistant(messages: ChatMessage[],
                         item: MessageView,
                         pending: PendingHistory,
                         index: number,
                         now: () => Date): number {
    const reasoning = item.reasoning ?? "";
    const tools = historyTools(item);
    if (!item.text && (reasoning || tools.length > 0)) {
        pending.reasoning += reasoning;
        pending.tools.push(...tools);
        return index;
    }
    messages.push({
        id: messageId(item, index),
        role: "assistant",
        text: item.text ?? "",
        reasoning: pending.reasoning + reasoning,
        tools: [...pending.tools, ...tools],
        status: item.interrupted ? "incomplete" : "complete",
        createdAt: messageDate(item.createdAt, now),
    });
    resetPending(pending);
    return index + 1;
}

function appendPending(messages: ChatMessage[],
                       pending: PendingHistory,
                       index: number,
                       now: () => Date): number {
    if (!pending.reasoning && pending.tools.length === 0) {
        return index;
    }
    messages.push({
        id: `history-${index}`,
        role: "assistant",
        text: "",
        reasoning: pending.reasoning,
        tools: pending.tools,
        status: "incomplete",
        createdAt: now(),
    });
    return index + 1;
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
        status: "incomplete",
        createdAt: messageDate(item.createdAt, now),
    };
}

function attachToolResults(messages: ChatMessage[],
                           pending: PendingHistory,
                           results: ToolResultView[]): void {
    for (const result of results) {
        const pendingTool = pending.tools.find(tool => matchesTool(tool, result));
        if (pendingTool) {
            applyToolResult(pendingTool, result);
            continue;
        }
        for (let index = messages.length - 1; index >= 0; index--) {
            const message = messages[index];
            if (message.role !== "assistant") {
                continue;
            }
            const tool = message.tools.find(item => matchesTool(item, result));
            if (tool) {
                applyToolResult(tool, result);
                break;
            }
        }
    }
}

function matchesTool(tool: ToolCall, result: ToolResultView): boolean {
    if (tool.id && result.id) {
        return tool.id === result.id;
    }
    return tool.name === result.name;
}

function applyToolResult(tool: ToolCall, result: ToolResultView): void {
    if (result.result !== undefined) {
        tool.result = result.result;
    }
    if (result.isError !== undefined) {
        tool.isError = result.isError;
    }
}

function historyTools(item: MessageView): ToolCall[] {
    return (item.toolCalls ?? []).map((tool, index) => ({
        id: tool.id ?? `history-tool-${index}`,
        name: tool.name ?? "unknown",
        arguments: tool.arguments ?? "{}",
    }));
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

function resetPending(pending: PendingHistory): void {
    pending.reasoning = "";
    pending.tools = [];
}
