import { useCallback, useEffect, useSyncExternalStore } from "react";
import {
    useAui,
    useAuiState,
    useExternalStoreRuntime,
    type AppendMessage,
    type AssistantRuntime,
    type AttachmentAdapter,
} from "@assistant-ui/react";
import { toThreadMessage } from "../adapters";
import { readAttachmentModelMeta } from "../adapters/attachment-adapter";
import type { FileAttachment } from "../sdk/types";
import type { SessionManager } from "../sdk/session-manager";
import type { ThreadSessionPool } from "./threadSessionPool";

export function createBoundThreadRuntimeHook(options: {
    pool: ThreadSessionPool;
    attachmentAdapter: AttachmentAdapter;
}): () => AssistantRuntime {
    return function useBoundThreadRuntime(): AssistantRuntime {
        const aui = useAui();
        const localId = useAuiState(s => s.threadListItem.id);
        const remoteId = useAuiState(s => s.threadListItem.remoteId);
        const sdk = options.pool.getForThread(localId);
        const snapshot = useSyncExternalStore(sdk.subscribe, sdk.getSnapshot);

        useEffect(() => {
            if (remoteId) {
                options.pool.bindRemote(localId, remoteId);
            }
        }, [localId, options.pool, remoteId]);

        const onNew = useCallback(async (message: AppendMessage) => {
            const initialized = await aui.threadListItem.initialize();
            const sessionId = initialized?.remoteId || remoteId || localId;
            await sendBackendMessage(sdk, sessionId, message);
        }, [aui, localId, remoteId, sdk]);

        const onCancel = useCallback(async () => {
            await sdk.cancel();
        }, [sdk]);

        return useExternalStoreRuntime({
            messages: snapshot.messages,
            isRunning: snapshot.running,
            isLoading: snapshot.loading,
            isSendDisabled: snapshot.loading,
            adapters: {attachments: options.attachmentAdapter},
            activeRunId: snapshot.activeRunId ?? undefined,
            convertMessage: toThreadMessage,
            onNew,
            onCancel,
        });
    };
}

export async function sendBackendMessage(
    sdk: SessionManager,
    sessionId: string,
    message: AppendMessage,
): Promise<void> {
    const attachments: FileAttachment[] = (message.attachments ?? []).map(item => {
        const meta = readAttachmentModelMeta(item, item.id);
        return {
            id: item.id,
            name: item.name,
            contentType: item.contentType ?? "application/octet-stream",
            size: meta.size,
        };
    });
    const fileIds = attachments.map(item => item.id);
    const modelFileIds = (message.attachments ?? [])
        .flatMap(item => readAttachmentModelMeta(item, item.id).modelFileIds);
    const hasDerived = modelFileIds.length !== fileIds.length
        || modelFileIds.some((id, idx) => id !== fileIds[idx]);
    await sdk.chat(
        sessionId,
        extractMessageText(message),
        fileIds,
        attachments,
        hasDerived ? modelFileIds : undefined,
    );
}

function extractMessageText(message: AppendMessage): string {
    const content = message.content;
    if (typeof content === "string") {
        return content;
    }
    const parts = Array.isArray(content) ? content : [content];
    return parts
        .filter(part => part && typeof part === "object"
            && (part as {type?: string}).type === "text")
        .map(part => (part as {text: string}).text)
        .join("\n");
}
