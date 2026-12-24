import type {ChatMessage, MessageView, ToolCall} from "./types";

type PendingHistory = {
    reasoning: string;
    tools: ToolCall[];
};

export function mergeHistory(items: MessageView[], now: () => Date): ChatMessage[] {
    const messages: ChatMessage[] = [];
    const pending: PendingHistory = {reasoning: "", tools: []};
    let index = 0;

    for (const item of items) {
        if (item.type === "user") {
            messages.push(userHistoryMessage(item, `history-${index++}`, now));
            resetPending(pending);
            continue;
        }
        if (item.type === "assistant") {
            index = appendAssistant(messages, item, pending, index, now);
        }
    }
    appendPending(messages, pending, `history-${index}`, now);
    return messages;
}

function userHistoryMessage(item: MessageView,
                            id: string,
                            now: () => Date): ChatMessage {
    return {
        id,
        role: "user",
        text: item.text ?? "",
        reasoning: "",
        tools: [],
        status: "complete",
        createdAt: now(),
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
        id: `history-${index}`,
        role: "assistant",
        text: item.text ?? "",
        reasoning: pending.reasoning + reasoning,
        tools: [...pending.tools, ...tools],
        status: item.interrupted ? "incomplete" : "complete",
        createdAt: now(),
    });
    resetPending(pending);
    return index + 1;
}

function appendPending(messages: ChatMessage[],
                       pending: PendingHistory,
                       id: string,
                       now: () => Date): void {
    if (!pending.reasoning && pending.tools.length === 0) {
        return;
    }
    messages.push({
        id,
        role: "assistant",
        text: "",
        reasoning: pending.reasoning,
        tools: pending.tools,
        status: "incomplete",
        createdAt: now(),
    });
}

function historyTools(item: MessageView): ToolCall[] {
    return (item.toolCalls ?? []).map((tool, index) => ({
        id: tool.id ?? `history-tool-${index}`,
        name: tool.name ?? "unknown",
        arguments: tool.arguments ?? "{}",
    }));
}

function resetPending(pending: PendingHistory): void {
    pending.reasoning = "";
    pending.tools = [];
}
