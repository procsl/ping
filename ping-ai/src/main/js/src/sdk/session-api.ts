import { createJsonRequester, type HttpClientOptions, type JsonRequester } from "./http";
import type { Channel } from "./channel";
import { parsePendingApproval, parseUsage } from "./protocol";
import type {
    MessagePartView,
    MessageView,
    PermissionRuleInput,
    SessionPage,
    SessionState,
    SessionUpdateInput,
    SessionView,
} from "./types";

export interface SessionApi {
    findSessions(offset?: number, limit?: number): Promise<SessionPage>;

    createSession(input?: SessionCreateInput): Promise<SessionView>;

    updateSession(sessionId: string, patch: SessionUpdateInput): Promise<SessionView>;

    generateSessionTitle(sessionId: string): Promise<SessionView>;

    findSession(sessionId: string): Promise<SessionView>;

    deleteSession(sessionId: string): Promise<void>;

    state(sessionId: string): Promise<SessionState>;

    findMessages(sessionId: string, view?: "all" | "pending" | "history"): Promise<MessageView[]>;

    reorderMessages(sessionId: string, orderedIds: string[]): Promise<MessageView[]>;

    updateMessageStatus(
        sessionId: string,
        messageId: string,
        status: "queued" | "steer",
    ): Promise<MessageView[]>;

    removeMessage(sessionId: string, messageId: string): Promise<MessageView[]>;
}

export type SessionApiOptions = HttpClientOptions & {
    transport?: Pick<Channel, "request">;
};

const SESSION_ROOT = "/v1/ai/sessions";

export function createSessionApi(options: SessionApiOptions = {}): SessionApi {
    const transport = options.transport;
    const httpRequest = createJsonRequester(options);
    const request: JsonRequester = transport
        ? async <T>(path: string, init?: RequestInit): Promise<T> => {
            const method = init?.method ?? "GET";
            const body = typeof init?.body === "string" ? JSON.parse(init.body) : init?.body;
            return await transport.request(method, path, body) as T;
        }
        : httpRequest;

    const findMessages = async (sessionId: string, view?: "all" | "pending" | "history"): Promise<MessageView[]> => {
        const query = view && view !== "all" ? `?view=${encodeURIComponent(view)}` : "";
        const wire = await request<WireMessageView[]>(`${sessionPath(sessionId)}/messages${query}`);
        return (wire ?? []).map(toMessageView);
    };

    const findSession = async (sessionId: string): Promise<SessionView> => {
        const wire = await request<WireSession>(sessionPath(sessionId));
        return toSessionView(wire);
    };

    const updateSession = async (sessionId: string, patch: SessionUpdateInput): Promise<SessionView> => {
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
                ...(patch.cancel !== undefined ? {cancel: patch.cancel} : {}),
                ...(patch.userMessageIndex !== undefined
                    ? {user_message_index: patch.userMessageIndex} : {}),
                ...(patch.generateTitle !== undefined
                    ? {generate_title: patch.generateTitle} : {}),
            }),
        });
        return toSessionView(wire);
    };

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
        async createSession(input: SessionCreateInput = {}) {
            const wire = await request<WireSession>(SESSION_ROOT, {
                method: "POST",
                body: JSON.stringify({
                    title: input.title ?? "新会话",
                    agent_id: input.agentId ?? null,
                    model_id: input.modelId ?? null,
                    model_name: input.modelName ?? null,
                    reasoning_effort: input.reasoningEffort ?? null,
                    tool_confirmations: input.toolConfirmations ?? null,
                    ...(input.sourceSessionId != null
                        ? {source_session_id: input.sourceSessionId} : {}),
                    ...(input.userMessageIndex != null
                        ? {user_message_index: input.userMessageIndex} : {}),
                    ...(input.permissionRules != null
                        ? {permission_rules: input.permissionRules} : {}),
                    ...(input.workspaceId != null ? {workspace_id: input.workspaceId} : {}),
                }),
            });
            return toSessionView(wire);
        },
        updateSession,
        async generateSessionTitle(sessionId) {
            return updateSession(sessionId, {generateTitle: true});
        },
        findSession,
        async deleteSession(sessionId) {
            await request<void>(sessionPath(sessionId), { method: "DELETE" });
        },
        async state(sessionId): Promise<SessionState> {
            const wire = await request<WireSession>(`${sessionPath(sessionId)}?projection=runtime`);
            return {
                status: wire.status ?? "IDLE",
                stopReason: wire.stop_reason ?? null,
                pendingApproval: parsePendingApproval(wire.pending_approval),
                title: wire.title ?? null,
            };
        },
        findMessages,
        async reorderMessages(sessionId, orderedIds) {
            const wire = await request<WireMessageView[]>(`${sessionPath(sessionId)}/messages`, {
                method: "PATCH",
                body: JSON.stringify({ ordered_ids: orderedIds }),
            });
            return (wire ?? []).map(toMessageView);
        },
        async updateMessageStatus(sessionId, messageId, status) {
            const wire = await request<WireMessageView[]>(
                `${messagePath(sessionId, messageId)}`,
                {
                    method: "PATCH",
                    body: JSON.stringify({ status }),
                },
            );
            return (wire ?? []).map(toMessageView);
        },
        async removeMessage(sessionId, messageId) {
            const wire = await request<WireMessageView[]>(
                `${messagePath(sessionId, messageId)}`,
                { method: "DELETE" },
            );
            return (wire ?? []).map(toMessageView);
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
    status?: string;
    stop_reason?: string | null;
    pending_approval?: unknown;
    workspace_id?: string | null;
    workspace_name?: string | null;
};

export type SessionCreateInput = {
    title?: string;
    agentId?: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string | null;
    toolConfirmations?: Record<string, boolean> | null;
    sourceSessionId?: string | null;
    userMessageIndex?: number | null;
    permissionRules?: PermissionRuleInput[] | null;
    workspaceId?: string | null;
};

type WireSessionPage = {
    total: number;
    items: WireSession[];
};

type WireMessageView = {
    id?: string;
    type: string;
    status?: string;
    delivery_status?: string | null;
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

function messagePath(sessionId: string, messageId: string): string {
    return `${sessionPath(sessionId)}/messages/${encodeURIComponent(messageId)}`;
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
        status: wire.status ?? "IDLE",
        stopReason: wire.stop_reason ?? null,
        pendingApproval: parsePendingApproval(wire.pending_approval),
        workspaceId: wire.workspace_id ?? null,
        workspaceName: wire.workspace_name ?? null,
    };
}

function toMessageView(wire: WireMessageView): MessageView {
    return {
        id: wire.id,
        type: wire.type,
        status: wire.status,
        deliveryStatus: wire.delivery_status ?? null,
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
