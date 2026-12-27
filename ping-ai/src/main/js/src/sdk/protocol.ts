import type {
    InboxItem,
    PendingApproval,
    StreamEvent,
    ToolCall,
    ToolResult,
    Usage,
} from "./types";

export function parseStreamEvent(raw: unknown): StreamEvent | null {
    if (!isRecord(raw) || typeof raw.type !== "string") {
        return null;
    }
    const payload = isRecord(raw.payload) ? raw.payload : {};
    switch (raw.type) {
        case "llm.text.delta":
            return {type: "llm.text.delta", text: stringValue(payload.text) ?? ""};
        case "llm.reasoning.delta":
            return {type: "llm.reasoning.delta", text: stringValue(payload.text) ?? ""};
        case "llm.tool_call":
            return parseToolCall(payload);
        case "llm.tool_result":
            return parseToolResult(payload);
        case "llm.approval_required": {
            const approval = parsePendingApproval(payload);
            return approval ? {type: "llm.approval_required", approval} : null;
        }
        case "llm.usage": {
            const usage = parseUsage(payload);
            return usage ? {type: "llm.usage", usage} : null;
        }
        case "llm.done":
            return parseDone(payload);
        case "llm.error":
            return parseError(payload);
        case "inbox.changed":
            return {type: "inbox.changed"};
        case "message.queued":
            return {type: "message.queued"};
        case "inbox.steered": {
            const item = parseInboxItem(payload.item);
            return item ? {type: "inbox.steered", item} : null;
        }
        default:
            return null;
    }
}

export function parsePendingApproval(raw: unknown): PendingApproval | null {
    if (!isRecord(raw)) {
        return null;
    }
    const questionId = stringValue(raw.question_id);
    const rawCalls = raw.tool_calls;
    if (!questionId || !Array.isArray(rawCalls)) {
        return null;
    }
    const toolCalls = rawCalls
        .map(parseApprovalToolCall)
        .filter(call => call.key !== "");
    return {questionId, toolCalls};
}

function parseApprovalToolCall(value: unknown) {
    const call = isRecord(value) ? value : {};
    return {
        key: stringValue(call.key) ?? "",
        name: stringValue(call.name) ?? "unknown",
        arguments: stringValue(call.arguments) ?? "{}",
        awaitingDecision: call.awaiting_decision !== false,
    };
}

function parseToolCall(payload: Record<string, unknown>): StreamEvent | null {
    const id = stringValue(payload.id);
    const name = stringValue(payload.name);
    if (!id || !name) {
        return null;
    }
    const toolCall: ToolCall = {
        id,
        name,
        arguments: stringValue(payload.arguments) ?? "{}",
    };
    return {type: "llm.tool_call", toolCall};
}

function parseToolResult(payload: Record<string, unknown>): StreamEvent {
    const toolResult: ToolResult = {
        id: stringValue(payload.id) ?? "",
        name: stringValue(payload.name) ?? "",
        result: stringValue(payload.result) ?? "",
        isError: payload.is_error === true,
    };
    return {type: "llm.tool_result", toolResult};
}

function parseDone(payload: Record<string, unknown>): StreamEvent {
    const reason = stringValue(payload.reason) ?? "stop";
    const usage = parseUsage(payload.usage);
    return usage
        ? {type: "llm.done", reason, usage}
        : {type: "llm.done", reason};
}

function parseError(payload: Record<string, unknown>): StreamEvent {
    return {
        type: "llm.error",
        code: stringValue(payload.code),
        message: stringValue(payload.message) ?? "Agent 执行失败",
    };
}

export function parseUsage(value: unknown): Usage | undefined {
    if (!isRecord(value)) {
        return undefined;
    }
    const promptTokens = numberValue(value.prompt_tokens);
    const completionTokens = numberValue(value.completion_tokens);
    const totalTokens = numberValue(value.total_tokens);
    if (promptTokens === undefined
        && completionTokens === undefined
        && totalTokens === undefined) {
        return undefined;
    }
    return {promptTokens, completionTokens, totalTokens};
}

function isRecord(value: unknown): value is Record<string, unknown> {
    return typeof value === "object" && value !== null && !Array.isArray(value);
}

function stringValue(value: unknown): string | undefined {
    return typeof value === "string" ? value : undefined;
}

function numberValue(value: unknown): number | undefined {
    return typeof value === "number" ? value : undefined;
}

export function parseInboxItem(raw: unknown): InboxItem | null {
    if (!isRecord(raw) || typeof raw.id !== "string" || !raw.id) {
        return null;
    }
    const rawAttachments = Array.isArray(raw.attachments) ? raw.attachments : [];
    const attachments = rawAttachments.filter(isRecord).map(item => ({
        id: String(item.id ?? ""),
        name: String(item.name ?? "file"),
        contentType: String(item.content_type ?? item.contentType ?? "application/octet-stream"),
        size: Number(item.size ?? 0),
    })).filter(item => item.id);
    const fileIds = Array.isArray(raw.file_ids)
        ? raw.file_ids.filter((v): v is string => typeof v === "string") : undefined;
    const modelFileIds = Array.isArray(raw.model_file_ids)
        ? raw.model_file_ids.filter((v): v is string => typeof v === "string") : undefined;
    return {
        id: raw.id,
        text: typeof raw.text === "string" ? raw.text : "",
        delivery: raw.delivery === "steer" ? "steer" : "queue",
        ...(attachments.length > 0 ? {attachments} : {}),
        ...(fileIds ? {fileIds} : {}),
        ...(modelFileIds ? {modelFileIds} : {}),
        ...(typeof raw.created_at === "string" ? {createdAt: raw.created_at} : {}),
    };
}

export function parseInboxList(raw: unknown): InboxItem[] {
    if (!Array.isArray(raw)) {
        return [];
    }
    return raw.map(parseInboxItem).filter((item): item is InboxItem => item !== null);
}
