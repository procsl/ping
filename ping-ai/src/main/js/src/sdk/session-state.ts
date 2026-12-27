import type {ApprovalToolCall, InboxItem, MessageView, PendingApproval} from "./types";

export function pendingInboxItems(items: MessageView[]): InboxItem[] {
    const result: InboxItem[] = [];
    for (const item of items) {
        if (item.deliveryStatus !== "queue" && item.deliveryStatus !== "steer") {
            continue;
        }
        result.push({
            id: item.id ?? defaultId(),
            text: item.text ?? "",
            delivery: item.deliveryStatus === "steer" ? "steer" : "queue",
            status: item.status,
            attachments: item.attachments,
            createdAt: item.createdAt,
        });
    }
    return result;
}

export function toDecisionBody(approval: PendingApproval,
                               choices: Record<string, boolean>,
                               message: string) {
    return {
        question_id: approval.questionId,
        decisions: approval.toolCalls.map(call =>
            toDecision(call, choices, message)),
    };
}

function toDecision(call: ApprovalToolCall,
                    choices: Record<string, boolean>,
                    message: string) {
    const approved = call.awaitingDecision
        ? choices[call.key] ?? true : true;
    return {
        tool_call_id: call.key,
        approved,
        message: call.awaitingDecision && !approved ? message : "",
    };
}

export function sessionPath(sessionId: string, action: string): string {
    return `/v1/ai/sessions/${encodeURIComponent(sessionId)}/${action}`;
}

export function frameErrorMessage(body: unknown, status: number): string {
    if (body && typeof body === "object" && "error_message" in body) {
        const message = (body as Record<string, unknown>).error_message;
        if (typeof message === "string" && message.length > 0) {
            return message;
        }
    }
    return `通道请求失败 (${status})`;
}

export function frameErrorCode(body: unknown): string | undefined {
    if (body && typeof body === "object" && "error_code" in body) {
        const code = (body as Record<string, unknown>).error_code;
        return typeof code === "string" ? code : undefined;
    }
    return undefined;
}

export function defaultId(): string {
    if (typeof crypto !== "undefined" && "randomUUID" in crypto) {
        return crypto.randomUUID();
    }
    return `${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

export function sameInbox(a: InboxItem[], b: InboxItem[]): boolean {
    if (a.length !== b.length) return false;
    return a.every((item, idx) => {
        const other = b[idx];
        return item.id === other.id && item.delivery === other.delivery
            && item.status === other.status
            && item.text === other.text
            && (item.attachments?.length ?? 0) === (other.attachments?.length ?? 0);
    });
}
