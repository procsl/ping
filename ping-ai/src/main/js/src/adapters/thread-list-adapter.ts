import type { RemoteThreadListAdapter } from "@assistant-ui/react";
import { createAssistantStream } from "assistant-stream";
import type { SessionApi } from "../sdk/session-api";
import type { PermissionRuleInput, SessionUpdateInput, SessionView } from "../sdk/types";

type ThreadMeta = Awaited<ReturnType<RemoteThreadListAdapter["list"]>>["threads"][number];

export type DraftThreadConfig = {
    agentId?: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string;
    toolConfirmations?: Record<string, boolean> | null;
    permissionRules?: PermissionRuleInput[] | null;
    workspaceId?: string | null;
};

export type ThreadListAdapterOptions = {
    sessionApi: SessionApi;
    getDraftConfig?: () => DraftThreadConfig;
    onError?: (error: unknown) => void;
    pageSize?: number;
};

const DEFAULT_TITLE = "新会话";
const STORE_KEY = "ping-ai-thread-list";

export function createThreadListAdapter(options: ThreadListAdapterOptions): RemoteThreadListAdapter {
    const pageSize = options.pageSize ?? 50;
    const report = async <T>(action: () => Promise<T>): Promise<T> => {
        try {
            return await action();
        } catch (error) {
            options.onError?.(error);
            throw error;
        }
    };

    return {
        storeKey: STORE_KEY,

        async list(params) {
            const parsed = params?.after ? Number.parseInt(params.after, 10) : 1;
            const offset = Number.isFinite(parsed) && parsed > 0 ? parsed : 1;
            const page = await report(() => options.sessionApi.findSessions(offset, pageSize));
            const nextCursor = offset * pageSize < page.total ? String(offset + 1) : undefined;
            return {
                threads: page.items.map(toThreadMeta),
                ...(nextCursor ? {nextCursor} : {}),
            };
        },

        async initialize(_localId, initOptions) {
            const draft = options.getDraftConfig?.() ?? {};
            const custom = isRecord(initOptions?.custom) ? initOptions.custom : {};
            const agentId = numberOrNull(custom.agentId) ?? draft.agentId ?? null;
            const modelId = numberOrNull(custom.modelId) ?? draft.modelId ?? null;
            const modelName = stringOrNull(custom.modelName) ?? draft.modelName ?? null;
            const reasoningEffort = stringOrNull(custom.reasoningEffort)
                ?? draft.reasoningEffort ?? "default";
            const toolConfirmations = isBooleanMap(custom.toolConfirmations)
                ? custom.toolConfirmations
                : draft.toolConfirmations ?? null;
            const permissionRules = permissionRulesInput(custom.permissionRules)
                ?? draft.permissionRules ?? null;
            const workspaceId = stringOrNull(custom.workspaceId) ?? stringOrNull(draft.workspaceId);
            const created = await report(() => options.sessionApi.createSession({
                title: DEFAULT_TITLE,
                agentId,
                modelId,
                modelName,
                reasoningEffort,
                toolConfirmations,
                ...(permissionRules != null ? {permissionRules} : {}),
                ...(workspaceId != null ? {workspaceId} : {}),
            }));
            return {remoteId: created.id};
        },

        async rename(remoteId, title) {
            await report(() => options.sessionApi.updateSession(remoteId, {title}));
        },

        async archive(remoteId) {
            await report(() => options.sessionApi.updateSession(remoteId, {archived: true}));
        },

        async unarchive(remoteId) {
            await report(() => options.sessionApi.updateSession(remoteId, {archived: false}));
        },

        async delete(remoteId) {
            await report(() => options.sessionApi.deleteSession(remoteId));
        },

        async fetch(threadId) {
            return toThreadMeta(await report(() => options.sessionApi.findSession(threadId)));
        },

        async updateCustom(remoteId, custom) {
            if (!custom) {
                return;
            }
            const patch: SessionUpdateInput = {};
            if ("agentId" in custom) patch.agentId = numberOrNull(custom.agentId);
            if ("modelId" in custom) patch.modelId = numberOrNull(custom.modelId);
            if ("modelName" in custom) patch.modelName = stringOrNull(custom.modelName);
            if ("reasoningEffort" in custom) patch.reasoningEffort = stringOrNull(custom.reasoningEffort);
            if ("toolConfirmations" in custom && isBooleanMap(custom.toolConfirmations)) {
                patch.toolConfirmations = custom.toolConfirmations;
            }
            await report(() => options.sessionApi.updateSession(remoteId, patch));
        },

        async generateTitle(remoteId) {
            const title = await report(async () => {
                let updated = await options.sessionApi.generateSessionTitle(remoteId);
                for (let attempt = 0; attempt < 10 && isUntitled(updated.title); attempt++) {
                    await new Promise(resolve => setTimeout(resolve, 200));
                    updated = await options.sessionApi.generateSessionTitle(remoteId);
                }
                return updated.title || DEFAULT_TITLE;
            });
            return createAssistantStream(async (controller) => {
                controller.appendText(title);
            });
        },
    };
}

function toThreadMeta(view: SessionView): ThreadMeta {
    return {
        status: view.archived ? "archived" : "regular",
        remoteId: view.id,
        ...(isUntitled(view.title) ? {} : {title: view.title}),
        ...(view.createdAt ? {lastMessageAt: validDate(view.createdAt)} : {}),
        custom: {
            agentId: view.agentId,
            modelId: view.modelId ?? null,
            modelName: view.modelName ?? null,
            reasoningEffort: view.reasoningEffort ?? "default",
            toolConfirmations: view.toolConfirmations ?? {},
            workspaceId: view.workspaceId ?? null,
            workspaceName: view.workspaceName ?? null,
            createdAt: view.createdAt,
        },
    };
}

function isUntitled(title: string | undefined): boolean {
    return !title || title.trim() === "" || title === DEFAULT_TITLE;
}

function validDate(value: string): Date | undefined {
    const date = new Date(value);
    return Number.isNaN(date.getTime()) ? undefined : date;
}

function isRecord(value: unknown): value is Record<string, unknown> {
    return Boolean(value) && typeof value === "object" && !Array.isArray(value);
}

function numberOrNull(value: unknown): number | null {
    return typeof value === "number" && Number.isFinite(value) ? value : null;
}

function stringOrNull(value: unknown): string | null {
    return typeof value === "string" && value.trim() !== "" ? value : null;
}

function permissionRulesInput(value: unknown): PermissionRuleInput[] | null {
    if (!Array.isArray(value)) {
        return null;
    }
    return value.map(item => {
        const record = isRecord(item) ? item : {};
        return {
            tool: stringOrNull(record.tool) ?? "*",
            resource: stringOrNull(record.resource) ?? "*",
            effect: stringOrNull(record.effect) ?? "ask",
        };
    });
}

function isBooleanMap(value: unknown): value is Record<string, boolean> {
    return isRecord(value) && Object.values(value).every(item => typeof item === "boolean");
}
