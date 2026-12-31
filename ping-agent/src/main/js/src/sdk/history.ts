import {mergeUsage} from "./messages";
import {parsePendingApproval, parseUsage} from "./protocol";
import type {
    ChatMessage,
    ChatMessagePart,
    InboxItem,
    PendingApproval,
    ToolCall,
    Usage,
    WireTimelineEvent,
} from "./types";

export type TimelineViewState = {
    messages: ChatMessage[];
    pendingApproval: PendingApproval | null;
    inbox: InboxItem[];
    queuePaused: boolean;
    running: boolean;
    activeRunId: string | null;
    status: string;
    error: string | null;
};

export function projectTimelineEvents(events: WireTimelineEvent[], now: () => Date = () => new Date()): TimelineViewState {
    const messages: ChatMessage[] = [];
    let pendingApproval: PendingApproval | null = null;
    let inbox: InboxItem[] = [];
    let queuePaused = false;
    let running = false;
    let activeRunId: string | null = null;
    let status = "IDLE";
    let error: string | null = null;

    for (const event of events) {
        const body = event.body ?? {};
        const createdAt = event.timestamp ? new Date(event.timestamp) : now();
        if (event.type === "message.user") {
            messages.push({
                id: stringOf(body.message_id) || event.id || event.cursor || String(messages.length),
                role: "user",
                text: stringOf(body.text),
                reasoning: "",
                tools: [],
                parts: stringOf(body.text) ? [{type: "text", text: stringOf(body.text)}] : [],
                status: "complete",
                createdAt,
            });
            continue;
        }
        if (event.type === "message.assistant") {
            const reasoning = stringOf(body.reasoning);
            const text = stringOf(body.text);
            const toolCalls = Array.isArray(body.tool_calls) ? body.tool_calls : [];
            const tools: ToolCall[] = [];
            for (const raw of toolCalls) {
                if (!raw || typeof raw !== "object") continue;
                const item = raw as Record<string, unknown>;
                tools.push({
                    id: stringOf(item.id),
                    name: stringOf(item.name) || "tool",
                    arguments: stringOf(item.arguments) || "{}",
                });
            }
            const parts: ChatMessagePart[] = [];
            if (reasoning) parts.push({type: "reasoning", text: reasoning});
            if (text) parts.push({type: "text", text});
            for (const tool of tools) parts.push({type: "tool", toolId: tool.id});
            messages.push({
                id: stringOf(body.message_id) || event.id || `msg-${messages.length}`,
                role: "assistant",
                text,
                reasoning,
                tools,
                parts,
                status: body.interrupted === true ? "incomplete" : "complete",
                createdAt,
            });
            continue;
        }
        if (event.type === "message.tool") {
            const results = Array.isArray(body.tool_results) ? body.tool_results : [];
            for (const raw of results) {
                if (!raw || typeof raw !== "object") continue;
                const item = raw as Record<string, unknown>;
                const id = stringOf(item.id);
                for (const message of messages) {
                    const target = message.tools.find(tool => tool.id === id);
                    if (target) {
                        target.result = stringOf(item.result);
                        target.isError = item.is_error === true;
                    }
                }
            }
            continue;
        }
        if (event.type === "session.status") {
            const label = stringOf(body.status) || "IDLE";
            status = label;
            running = label === "RUNNING";
            activeRunId = stringOf(body.run_id) || activeRunId;
            if (label !== "PARKED") pendingApproval = null;
            for (const message of messages) {
                if (message.status === "running") {
                    message.status = stringOf(body.stop_reason) === "END_TURN" ? "complete" : "incomplete";
                }
            }
            continue;
        }
        if (event.type === "approval.requested") {
            pendingApproval = parsePendingApproval(body);
            continue;
        }
        if (event.type === "approval.decided") {
            const questionId = stringOf(body.question_event_id);
            if (!questionId || pendingApproval?.questionId === questionId) pendingApproval = null;
            continue;
        }
        if (event.type === "queue.changed") {
            inbox = queueInbox(body.items);
            queuePaused = body.paused === true;
            continue;
        }
        if (event.type === "llm.usage") {
            const usage = parseUsage(body);
            const lastAssistant = [...messages].reverse().find(m => m.role === "assistant");
            if (usage && lastAssistant) {
                lastAssistant.usage = mergeUsage(lastAssistant.usage, usage);
            }
            continue;
        }
        if (event.type === "llm.error") {
            const message = stringOf(body.message) || "回合执行失败";
            error = message;
            messages.push({
                id: event.id || `err-${messages.length}`,
                role: "error",
                text: message,
                reasoning: "",
                tools: [],
                parts: [{type: "text", text: message}],
                status: "incomplete",
                createdAt,
            });
        }
    }

    return {messages, pendingApproval, inbox, queuePaused, running, activeRunId, status, error};
}

export function withLiveBubble(messages: ChatMessage[],
                               live: {turnId: string; text: string; reasoning: string} | null,
                               now: () => Date): ChatMessage[] {
    if (!live || (!live.text && !live.reasoning)) return messages;
    const id = `live-${live.turnId}`;
    const parts: ChatMessagePart[] = [];
    if (live.reasoning) parts.push({type: "reasoning", text: live.reasoning});
    if (live.text) parts.push({type: "text", text: live.text});
    const bubble: ChatMessage = {
        id,
        role: "assistant",
        text: live.text,
        reasoning: live.reasoning,
        tools: [],
        parts,
        status: "running",
        createdAt: now(),
    };
    const index = messages.findIndex(m => m.id === id);
    return index >= 0 ? messages.map((m, i) => i === index ? bubble : m) : [...messages, bubble];
}

function queueInbox(raw: unknown): InboxItem[] {
    if (!Array.isArray(raw)) return [];
    const items: InboxItem[] = [];
    for (const entry of raw) {
        if (!entry || typeof entry !== "object") continue;
        const map = entry as Record<string, unknown>;
        const id = map.item_id == null ? "" : String(map.item_id);
        if (!id) continue;
        items.push({
            id,
            text: map.text == null ? "" : String(map.text),
            delivery: map.delivery ? String(map.delivery).toUpperCase() === "STEER" ? "steer" : "queue" : "queue",
        });
    }
    return items;
}

function stringOf(value: unknown): string {
    return value == null ? "" : String(value);
}
