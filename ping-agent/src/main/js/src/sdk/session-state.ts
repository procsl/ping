import type {InboxItem} from "./types";

export function sessionPath(sessionId: string, action?: string): string {
    const base = `/v1/ai/sessions/${encodeURIComponent(sessionId)}`;
    return action ? `${base}/${action}` : base;
}

export function frameErrorMessage(body: unknown, status: number): string {
    if (body && typeof body === "object") {
        const record = body as Record<string, unknown>;
        const msg = record.error_message ?? record.message;
        if (typeof msg === "string" && msg.length > 0) return msg;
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
            && item.text === other.text;
    });
}
