import {createJsonRequester, type HttpClientOptions} from "./http";
import {parsePendingApproval} from "./protocol";
import type {
    MessageView,
    SessionPage,
    SessionState,
    SessionView,
} from "./types";

export interface SessionApi {
    findSessions(offset?: number, limit?: number): Promise<SessionPage>;

    createSession(title: string): Promise<SessionView>;

    findSession(sessionId: string): Promise<SessionView>;

    deleteSession(sessionId: string): Promise<void>;

    state(sessionId: string): Promise<SessionState>;

    findMessages(sessionId: string): Promise<MessageView[]>;
}

export type SessionApiOptions = HttpClientOptions;

const SESSION_ROOT = "/v1/ai/sessions";

export function createSessionApi(options: SessionApiOptions = {}): SessionApi {
    const request = createJsonRequester(options);

    return {
        async findSessions(offset = 1, limit = 50) {
            const wire = await request<WireSessionPage>(
                `${SESSION_ROOT}?offset=${offset}&limit=${limit}`);
            return {
                total: wire.total,
                items: wire.items.map(toSessionView),
            };
        },
        async createSession(title) {
            const wire = await request<WireSession>(SESSION_ROOT, {
                method: "POST",
                body: JSON.stringify({title}),
            });
            return toSessionView(wire);
        },
        async findSession(sessionId) {
            const wire = await request<WireSession>(sessionPath(sessionId));
            return toSessionView(wire);
        },
        async deleteSession(sessionId) {
            await request<void>(sessionPath(sessionId), {method: "DELETE"});
        },
        async state(sessionId) {
            const wire = await request<WireSessionState>(
                `${sessionPath(sessionId)}/state`);
            return toSessionState(wire);
        },
        async findMessages(sessionId) {
            const wire = await request<WireMessageView[]>(
                `${sessionPath(sessionId)}/messages`);
            return wire.map(toMessageView);
        },
    };
}

type WireSession = {
    id: string;
    title: string;
    created_at: string;
    expires_at: string | null;
};

type WireSessionPage = {
    total: number;
    items: WireSession[];
};

type WireSessionState = {
    status: string;
    stop_reason?: string | null;
    pending_approval?: unknown;
};

type WireMessageView = {
    type: string;
    text: string;
    reasoning?: string;
    interrupted?: boolean;
    tool_calls?: Array<{
        id?: string;
        name?: string;
        arguments?: string;
    }>;
};

function sessionPath(sessionId: string): string {
    return `${SESSION_ROOT}/${encodeURIComponent(sessionId)}`;
}

function toSessionView(wire: WireSession): SessionView {
    return {
        id: wire.id,
        title: wire.title,
        createdAt: wire.created_at,
        expiresAt: wire.expires_at ?? null,
    };
}

function toSessionState(wire: WireSessionState): SessionState {
    return {
        status: wire.status,
        stopReason: wire.stop_reason ?? null,
        pendingApproval: parsePendingApproval(wire.pending_approval),
    };
}

function toMessageView(wire: WireMessageView): MessageView {
    return {
        type: wire.type,
        text: wire.text,
        reasoning: wire.reasoning,
        interrupted: wire.interrupted,
        toolCalls: wire.tool_calls?.map(call => ({
            id: call.id,
            name: call.name,
            arguments: call.arguments,
        })),
    };
}
