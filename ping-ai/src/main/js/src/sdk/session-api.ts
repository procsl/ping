import type {Channel} from "./channel";
import {createJsonRequester, type HttpClientOptions, type JsonRequester} from "./http";
import {
    parseRuntimeSnapshot,
} from "./protocol";
import type {
    CommandBody,
    HistoryPageWire,
    PermissionRuleInput,
    RuntimeSessionSnapshot,
    SessionPage,
    SessionUpdateInput,
    SessionView,
    SubmissionAckWire,
} from "./types";
import {defaultId, sessionPath} from "./session-state";

export interface SessionApi {
    findSessions(offset?: number, limit?: number): Promise<SessionPage>;

    createSession(input?: SessionCreateInput): Promise<SessionView>;

    updateSession(sessionId: string, patch: SessionUpdateInput): Promise<SessionView>;

    findSession(sessionId: string): Promise<SessionView>;

    snapshot(sessionId: string): Promise<RuntimeSessionSnapshot>;

    deleteSession(sessionId: string): Promise<void>;

    history(sessionId: string, cursor?: string | null, limit?: number,
             direction?: "forward" | "backward"): Promise<HistoryPageWire>;

    submit(sessionId: string, command: CommandBody): Promise<SubmissionAckWire>;
}

export type SessionCreateInput = {
    title?: string | null;
    agentId?: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string | null;
    toolConfirmations?: Record<string, boolean> | null;
    permissionRules?: PermissionRuleInput[] | null;
    workspaceId?: string | null;
    sourceSessionId?: string | null;
    userMessageIndex?: number | null;
};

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

    const requestViaChannel = async <T>(method: string, path: string, body?: unknown): Promise<T> => {
        if (transport) return await transport.request(method, path, body) as T;
        return await request<T>(path, {
            method,
            ...(body !== undefined ? {body: JSON.stringify(body)} : {}),
        });
    };

    const snapshot = async (sessionId: string): Promise<RuntimeSessionSnapshot> => {
        const raw = await requestViaChannel<unknown>("GET", sessionPath(sessionId));
        return parseRuntimeSnapshot(raw);
    };

    const findSession = async (sessionId: string): Promise<SessionView> => toSessionView(await snapshot(sessionId));

    return {
        async findSessions(offset = 1, limit = 50) {
            const raw = await requestViaChannel<{total?: number; items?: unknown[]}>(
                "GET", `${SESSION_ROOT}?offset=${offset}&limit=${limit}`);
            const items = Array.isArray(raw?.items) ? raw.items.map(item =>
                toSessionView(parseRuntimeSnapshot(item))) : [];
            return {total: typeof raw?.total === "number" ? raw.total : items.length, items};
        },

        async createSession(input: SessionCreateInput = {}) {
            const body: Record<string, unknown> = {};
            if (input.title != null) body.title = input.title;
            if (input.agentId != null) body.agent_id = input.agentId;
            if (input.modelId != null || input.modelName != null) {
                // SessionSpec carries model fields directly on create
                if (input.modelId != null) body.model_id = input.modelId;
                if (input.modelName != null) body.model_name = input.modelName;
            }
            if (input.reasoningEffort != null) body.reasoning_effort = input.reasoningEffort;
            if (input.toolConfirmations != null) body.tool_confirmations = input.toolConfirmations;
            if (input.permissionRules != null) body.permission_rules = input.permissionRules;
            if (input.workspaceId != null) body.workspace_id = input.workspaceId;
            if (input.sourceSessionId != null && input.sourceSessionId !== "") {
                body.origin = {
                    session_id: input.sourceSessionId,
                    user_message_index: input.userMessageIndex ?? null,
                };
            }
            const raw = await requestViaChannel<unknown>("POST", SESSION_ROOT, body);
            return toSessionView(parseRuntimeSnapshot(raw));
        },

        async updateSession(sessionId: string, patch: SessionUpdateInput) {
            const values: Record<string, unknown> = {};
            const clear: string[] = [];
            if (patch.agentId !== undefined) {
                if (patch.agentId === null) clear.push("agent.default_id");
                else values["agent.default_id"] = patch.agentId;
            }
            if (patch.modelId !== undefined || patch.modelName !== undefined) {
                if (patch.modelId == null && patch.modelName == null) {
                    clear.push("model.default_ref");
                } else {
                    values["model.default_ref"] = {
                        ...(patch.modelId != null ? {config_id: patch.modelId} : {}),
                        ...(patch.modelName != null ? {model_name: patch.modelName} : {}),
                    };
                }
            }
            if (patch.reasoningEffort !== undefined) {
                if (patch.reasoningEffort == null) clear.push("runtime.reasoning_effort");
                else values["runtime.reasoning_effort"] = patch.reasoningEffort;
            }
            if (patch.toolConfirmations !== undefined) {
                values["tools.confirmations"] = patch.toolConfirmations ?? {};
            }
            const command: CommandBody = {
                type: "configure",
                ...(patch.title !== undefined ? {title: patch.title} : {}),
                ...(patch.archived !== undefined ? {archived: patch.archived} : {}),
                values,
                clear,
                command_id: defaultId(),
            };
            const raw = await requestViaChannel<unknown>("PUT", sessionPath(sessionId), command);
            return toSessionView(parseRuntimeSnapshot(raw));
        },

        findSession,

        snapshot,

        async deleteSession(sessionId: string) {
            await requestViaChannel<unknown>("DELETE", sessionPath(sessionId));
        },

        async history(sessionId: string, cursor?: string | null, limit = 200,
                      direction: "forward" | "backward" = "forward") {
            const params = new URLSearchParams({limit: String(limit), direction});
            if (cursor != null && cursor !== "") params.set("cursor", cursor);
            const raw = await requestViaChannel<Partial<HistoryPageWire>>(
                "GET", `${sessionPath(sessionId, "history")}?${params.toString()}`);
            const items = Array.isArray(raw?.items) ? raw.items : [];
            return {
                items,
                first_cursor: raw?.first_cursor ?? null,
                last_cursor: raw?.last_cursor ?? null,
                has_more: raw?.has_more === true,
            };
        },

        async submit(sessionId: string, command: CommandBody) {
            const body = {...command, command_id: command.command_id ?? defaultId()};
            return await requestViaChannel<SubmissionAckWire>(
                "POST", sessionPath(sessionId, "commands"), body);
        },
    };
}

export function toSessionView(snapshot: RuntimeSessionSnapshot): SessionView {
    return {
        id: snapshot.session_id,
        title: snapshot.metadata.title,
        agentId: snapshot.config.agent_id,
        modelId: snapshot.config.model_id ?? null,
        modelName: snapshot.config.model_name ?? null,
        reasoningEffort: snapshot.config.reasoning_effort ?? null,
        toolConfirmations: snapshot.config.tool_confirmations ?? {},
        archived: snapshot.metadata.archived,
        createdAt: snapshot.metadata.created_at,
        expiresAt: snapshot.metadata.expires_at,
        status: snapshot.state.type ?? "IDLE",
        stopReason: snapshot.state.stop_reason ?? null,
        pendingApproval: null,
        workspaceId: snapshot.config.workspace_id ?? null,
    };
}
