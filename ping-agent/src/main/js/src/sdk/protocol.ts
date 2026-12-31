import type {
    ApprovalToolCall,
    InboxItem,
    PendingApproval,
    RuntimeSessionSnapshot,
    Usage,
    WireTimelineEvent,
} from "./types";

export function parseTimelineEvent(raw: unknown): WireTimelineEvent | null {
    if (!isRecord(raw) || typeof raw.type !== "string") return null;
    const body = isRecord(raw.body) ? raw.body : {};
    return {
        type: raw.type,
        id: stringValue(raw.id) ?? null,
        cursor: stringValue(raw.cursor) ?? null,
        timestamp: stringValue(raw.timestamp) ?? null,
        body,
    };
}

export function parseRuntimeSnapshot(raw: unknown): RuntimeSessionSnapshot {
    if (!isRecord(raw) || typeof raw.session_id !== "string") {
        throw new Error("无效的会话快照响应");
    }
    const metadata = isRecord(raw.metadata) ? raw.metadata : {};
    const config = isRecord(raw.config) ? raw.config : {};
    const state = isRecord(raw.state) ? raw.state : {};
    return {
        session_id: raw.session_id,
        metadata: {
            title: stringValue(metadata.title) ?? "新会话",
            archived: metadata.archived === true,
            created_at: stringValue(metadata.created_at) ?? "",
            expires_at: stringValue(metadata.expires_at) ?? null,
        },
        config: {
            agent_id: numberValue(config.agent_id) ?? null,
            model_id: numberValue(config.model_id) ?? null,
            model_name: stringValue(config.model_name) ?? null,
            reasoning_effort: stringValue(config.reasoning_effort) ?? null,
            workspace_id: stringValue(config.workspace_id) ?? null,
            tool_confirmations: booleanMap(config.tool_confirmations),
        },
        state: {
            type: stringValue(state.type) ?? "IDLE",
            stop_reason: stringValue(state.stop_reason) ?? null,
            run_id: stringValue(state.run_id) ?? null,
            queue_paused: state.queue_paused === true,
            queue: isRecord(state.queue) ? state.queue as {items?: Array<Record<string, unknown>>} : {items: []},
            pending_approval: state.pending_approval ?? null,
            last_error: state.last_error ?? null,
        },
    };
}

export function parsePendingApproval(raw: unknown): PendingApproval | null {
    if (!isRecord(raw)) return null;
    const questionId = stringValue(raw.question_id) ?? stringValue(raw.questionId);
    const rawCalls = Array.isArray(raw.calls) ? raw.calls
        : Array.isArray(raw.tool_calls) ? raw.tool_calls : null;
    if (!questionId || !rawCalls) return null;
    const toolCalls = rawCalls.filter(isRecord).map(call => ({
        key: stringValue(call.key) ?? "",
        name: stringValue(call.name) ?? "unknown",
        arguments: stringValue(call.arguments) ?? "{}",
        awaitingDecision: call.awaiting_decision !== false && call.awaitingDecision !== false,
    })).filter(call => call.key !== "");
    return {questionId, toolCalls};
}

export function parseUsage(value: unknown): Usage | undefined {
    if (!isRecord(value)) return undefined;
    const promptTokens = numberValue(value.prompt_tokens);
    const completionTokens = numberValue(value.completion_tokens);
    const totalTokens = numberValue(value.total_tokens);
    if (promptTokens === undefined && completionTokens === undefined && totalTokens === undefined) {
        return undefined;
    }
    return {promptTokens, completionTokens, totalTokens};
}

export function queueItemsToInbox(raw: unknown): InboxItem[] {
    const list = isRecord(raw) && Array.isArray(raw.items) ? raw.items : Array.isArray(raw) ? raw : [];
    const result: InboxItem[] = [];
    for (const entry of list) {
        if (!isRecord(entry)) continue;
        const id = stringValue(entry.item_id) ?? stringValue(entry.id);
        if (!id) continue;
        const deliveryRaw = String(entry.delivery ?? "QUEUE").toLowerCase();
        const fileIds = Array.isArray(entry.file_ids)
            ? entry.file_ids.filter((v): v is string => typeof v === "string") : undefined;
        result.push({
            id,
            text: stringValue(entry.text) ?? "",
            delivery: deliveryRaw === "steer" ? "steer" : "queue",
            status: stringValue(entry.status) ?? "QUEUED",
            ...(fileIds && fileIds.length > 0 ? {fileIds, attachments: fileIds.map(fileId => ({
                id: fileId, name: fileId, contentType: "application/octet-stream", size: 0,
            }))} : {}),
        });
    }
    return result;
}

export function isRecord(value: unknown): value is Record<string, unknown> {
    return typeof value === "object" && value !== null && !Array.isArray(value);
}

export function stringValue(value: unknown): string | undefined {
    return typeof value === "string" ? value : undefined;
}

export function numberValue(value: unknown): number | undefined {
    return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function booleanMap(value: unknown): Record<string, boolean> {
    if (!isRecord(value)) return {};
    const result: Record<string, boolean> = {};
    for (const [key, item] of Object.entries(value)) {
        if (typeof item === "boolean") result[key] = item;
    }
    return result;
}

export function approvalToolCalls(value: PendingApproval | null): ApprovalToolCall[] {
    return value ? value.toolCalls : [];
}
