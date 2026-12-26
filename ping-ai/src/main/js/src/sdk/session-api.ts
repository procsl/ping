import { createJsonRequester, type HttpClientOptions } from "./http";
import { parseInboxList, parsePendingApproval, parseUsage } from "./protocol";
import type {
    MessagePartView,
    MessageView,
    InboxItem,
    SessionPage,
    SessionUpdateInput,
    SessionState,
    SessionView,
} from "./types";

export interface SessionApi {
    findSessions(offset?: number, limit?: number): Promise<SessionPage>;

    createSession(input: SessionCreateInput): Promise<SessionView>;

    updateSession(sessionId: string, patch: SessionUpdateInput): Promise<SessionView>;

    renameSession(sessionId: string, title: string): Promise<SessionView>;

    generateSessionTitle(sessionId: string): Promise<SessionView>;

    findSession(sessionId: string): Promise<SessionView>;

    deleteSession(sessionId: string): Promise<void>;

    branchSession(
        sessionId: string,
        userMessageIndex: number,
    ): Promise<SessionView>;

    rewindSession(sessionId: string, userMessageIndex: number): Promise<void>;

    state(sessionId: string): Promise<SessionState>;

    findMessages(sessionId: string): Promise<MessageView[]>;

    inbox(sessionId: string): Promise<InboxItem[]>;

    addInbox(sessionId: string, input: {
        text: string;
        fileIds?: string[];
        modelFileIds?: string[];
        delivery: "queue" | "steer";
        first?: boolean;
    }): Promise<InboxItem[]>;

    inboxAction(sessionId: string, input: {
        itemId: string;
        action: "remove" | "undo" | "reorder" | "to_queue" | "steer_now";
        orderedIds?: string[];
    }): Promise<InboxItem[]>;
}

export type SessionApiOptions = HttpClientOptions;

const SESSION_ROOT = "/v1/ai/sessions";

export function createSessionApi(options: SessionApiOptions = {}): SessionApi {
    const request = createJsonRequester(options);

    return {
        async findSessions(offset = 1, limit = 50) {
            const wire = await request<WireSessionPage>(
                `${SESSION_ROOT}?offset=${offset}&limit=${limit}`,
            );
            return {
                total: wire.total,
                items: wire.items.map(toSessionView),
            };
        },
        async createSession(input) {
            const wire = await request<WireSession>(SESSION_ROOT, {
                method: "POST",
                body: JSON.stringify({
                    title: input.title ?? "新会话",
                    agent_id: input.agentId ?? null,
                    model_id: input.modelId ?? null,
                    model_name: input.modelName ?? null,
                    reasoning_effort: input.reasoningEffort ?? null,
                    tool_confirmations: input.toolConfirmations ?? null,
                }),
            });
            return toSessionView(wire);
        },
        async updateSession(sessionId, patch) {
            const wire = await request<WireSession>(sessionPath(sessionId), {
                method: "PUT",
                body: JSON.stringify({
                    ...(patch.title !== undefined ? {title: patch.title} : {}),
                    ...(patch.agentId !== undefined ? {agent_id: patch.agentId} : {}),
                    ...(patch.modelId !== undefined ? {model_id: patch.modelId} : {}),
                    ...(patch.modelName !== undefined ? {model_name: patch.modelName} : {}),
                    ...(patch.reasoningEffort !== undefined
                        ? {reasoning_effort: patch.reasoningEffort} : {}),
                    ...(patch.toolConfirmations !== undefined
                        ? {tool_confirmations: patch.toolConfirmations} : {}),
                    ...(patch.archived !== undefined ? {archived: patch.archived} : {}),
                }),
            });
            return toSessionView(wire);
        },
        async renameSession(sessionId, title) {
            return this.updateSession(sessionId, {title});
        },
        async generateSessionTitle(sessionId) {
            const wire = await request<WireSession>(
                `${sessionPath(sessionId)}/title/generate`,
                {method: "POST"},
            );
            return toSessionView(wire);
        },
        async findSession(sessionId) {
            const wire = await request<WireSession>(sessionPath(sessionId));
            return toSessionView(wire);
        },
        async deleteSession(sessionId) {
            await request<void>(sessionPath(sessionId), { method: "DELETE" });
        },
        async branchSession(sessionId, userMessageIndex) {
            const wire = await request<WireSession>(
                `${sessionPath(sessionId)}/branch`,
                {
                    method: "POST",
                    body: JSON.stringify({
                        user_message_index: userMessageIndex,
                    }),
                },
            );
            return toSessionView(wire);
        },
        async rewindSession(sessionId, userMessageIndex) {
            await request<void>(`${sessionPath(sessionId)}/rewind`, {
                method: "POST",
                body: JSON.stringify({ user_message_index: userMessageIndex }),
            });
        },
        async state(sessionId) {
            const wire = await request<WireSessionState>(
                `${sessionPath(sessionId)}/state`,
            );
            return toSessionState(wire);
        },
        async findMessages(sessionId) {
            const wire = await request<WireMessageView[]>(
                `${sessionPath(sessionId)}/messages`,
            );
            return wire.map(toMessageView);
        },
        async inbox(sessionId) {
            const wire = await request<unknown>(`${sessionPath(sessionId)}/inbox`);
            return parseInboxList(wire);
        },
        async addInbox(sessionId, input) {
            const wire = await request<unknown>(`${sessionPath(sessionId)}/inbox`, {
                method: "POST",
                body: JSON.stringify({
                    text: input.text,
                    ...(input.fileIds?.length ? {file_ids: input.fileIds} : {}),
                    ...(input.modelFileIds?.length ? {model_file_ids: input.modelFileIds} : {}),
                    delivery: input.delivery,
                    first: input.first === true,
                }),
            });
            return parseInboxList(wire);
        },
        async inboxAction(sessionId, input) {
            const wire = await request<unknown>(`${sessionPath(sessionId)}/inbox/action`, {
                method: "POST",
                body: JSON.stringify({
                    item_id: input.itemId,
                    action: input.action,
                    ...(input.orderedIds ? {ordered_ids: input.orderedIds} : {}),
                }),
            });
            return parseInboxList(wire);
        },
    };
}

type WireSession = {
    id: string;
    title: string;
    agent_id?: number | null;
    model_id?: number | null;
    model_name?: string | null;
    reasoning_effort?: string | null;
    tool_confirmations?: Record<string, boolean>;
    archived?: boolean;
    created_at: string;
    expires_at: string | null;
};

export type SessionCreateInput = {
    title?: string;
    agentId?: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string | null;
    toolConfirmations?: Record<string, boolean> | null;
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
    id?: string;
    type: string;
    text: string;
    reasoning?: string;
    interrupted?: boolean;
    tool_calls?: Array<{
        id?: string;
        name?: string;
        arguments?: string;
    }>;
    tool_results?: Array<{
        id?: string;
        name?: string;
        result?: string;
        is_error?: boolean;
    }>;
    parts?: Array<{
        type: string;
        text?: string | null;
        id?: string | null;
        name?: string | null;
        arguments?: string | null;
    }>;
    attachments?: Array<{
        id: string;
        name: string;
        content_type: string;
        size: number;
    }>;
    created_at?: string;
    usage?: {
        prompt_tokens?: number;
        completion_tokens?: number;
        total_tokens?: number;
    };
};

function sessionPath(sessionId: string): string {
    return `${SESSION_ROOT}/${encodeURIComponent(sessionId)}`;
}

function toSessionView(wire: WireSession): SessionView {
    return {
        id: wire.id,
        title: wire.title,
        agentId: wire.agent_id ?? null,
        modelId: wire.model_id ?? null,
        modelName: wire.model_name ?? null,
        reasoningEffort: wire.reasoning_effort ?? null,
        toolConfirmations: wire.tool_confirmations ?? {},
        archived: wire.archived === true,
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
        id: wire.id,
        type: wire.type,
        text: wire.text,
        reasoning: wire.reasoning,
        interrupted: wire.interrupted,
        toolCalls: wire.tool_calls?.map((call) => ({
            id: call.id,
            name: call.name,
            arguments: call.arguments,
        })),
        toolResults: wire.tool_results?.map((result) => ({
            id: result.id,
            name: result.name,
            result: result.result,
            isError: result.is_error === true,
        })),
        parts: wire.parts
            ?.map(toMessagePart)
            .filter((part): part is MessagePartView => part !== null),
        attachments: wire.attachments?.map((item) => ({
            id: item.id,
            name: item.name,
            contentType: item.content_type,
            size: item.size,
        })),
        createdAt: wire.created_at,
        usage: parseUsage(wire.usage),
    };
}

function toMessagePart(wire: {
    type: string;
    text?: string | null;
    id?: string | null;
    name?: string | null;
    arguments?: string | null;
}): MessagePartView | null {
    if (wire.type === "text" && typeof wire.text === "string") {
        return { type: "text", text: wire.text };
    }
    if (wire.type === "reasoning" && typeof wire.text === "string") {
        return { type: "reasoning", text: wire.text };
    }
    if (wire.type === "tool_call") {
        return {
            type: "tool_call",
            id: wire.id ?? undefined,
            name: wire.name ?? undefined,
            arguments: wire.arguments ?? undefined,
        };
    }
    return null;
}
