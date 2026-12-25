import type {
    AttachmentAdapter,
    CompleteAttachment,
    PendingAttachment,
} from "@assistant-ui/react";
import type {FileApi, UploadedFile} from "./file-api";
import {MEDIA_FILE_ACCEPT, extractVideoFrameFiles, isVideoMedia, needsAudioTranscode, transcodeAudioToWavFile} from "./media-prepare";

export {MEDIA_FILE_ACCEPT};

type SizedAttachment = CompleteAttachment & {size?: number; modelFileIds?: string[]};

export function createMediaAttachmentAdapter(fileApi: FileApi): AttachmentAdapter {
    const uploadedByLocalId = new Map<string, UploadedFile>();
    const modelIdsByLocalId = new Map<string, string[]>();
    const derivedIdsByLocalId = new Map<string, string[]>();

    return {
        accept: MEDIA_FILE_ACCEPT,

        async *add({file}): AsyncGenerator<PendingAttachment, void> {
            const localId = crypto.randomUUID();
            const kind = attachmentKind(file.type);
            const base = {
                id: localId,
                type: kind,
                name: file.name,
                contentType: file.type || undefined,
                file,
            };
            yield {
                ...base,
                status: {type: "running", reason: "uploading", progress: 0},
            };
            try {
                const uploaded = await fileApi.upload(file);
                uploadedByLocalId.set(localId, uploaded);
                const modelIds = await prepareModelInputs(file, uploaded.id, fileApi, localId, derivedIdsByLocalId);
                modelIdsByLocalId.set(localId, modelIds);
                yield {
                    ...base,
                    name: uploaded.name,
                    contentType: uploaded.contentType,
                    status: {type: "requires-action", reason: "composer-send"},
                };
            } catch (error) {
                yield {
                    ...base,
                    status: {
                        type: "incomplete",
                        reason: "error",
                        message: error instanceof Error ? error.message : String(error),
                    },
                };
            }
        },

        async send(attachment) {
            const uploaded = uploadedByLocalId.get(attachment.id);
            if (!uploaded) {
                throw new Error(`附件尚未上传成功: ${attachment.name}`);
            }
            uploadedByLocalId.delete(attachment.id);
            const modelFileIds = modelIdsByLocalId.get(attachment.id) ?? [uploaded.id];
            modelIdsByLocalId.delete(attachment.id);
            derivedIdsByLocalId.delete(attachment.id);
            const complete: SizedAttachment = {
                id: uploaded.id,
                type: attachmentKind(uploaded.contentType),
                name: uploaded.name,
                contentType: uploaded.contentType,
                status: {type: "complete"},
                content: [],
                size: uploaded.size,
                modelFileIds,
            };
            return complete;
        },

        async remove(attachment) {
            const uploaded = uploadedByLocalId.get(attachment.id);
            const derivedIds = derivedIdsByLocalId.get(attachment.id) ?? [];
            uploadedByLocalId.delete(attachment.id);
            modelIdsByLocalId.delete(attachment.id);
            derivedIdsByLocalId.delete(attachment.id);
            const idsToRemove = [
                ...(uploaded ? [uploaded.id] : []),
                ...derivedIds.filter(id => id !== uploaded?.id),
            ];
            for (const id of idsToRemove) {
                try {
                    await fileApi.remove(id);
                } catch {
                    // 文件已被引用或网络异常时，仍允许从前端草稿移除
                }
            }
        },
    };
}

async function prepareModelInputs(
    file: File,
    uploadedId: string,
    fileApi: FileApi,
    localId: string,
    derivedIdsByLocalId: Map<string, string[]>,
): Promise<string[]> {
    try {
        if (needsAudioTranscode(file.type, file.name)) {
            const wav = await transcodeAudioToWavFile(file);
            const uploadedWav = await fileApi.upload(wav);
            derivedIdsByLocalId.set(localId, [uploadedWav.id]);
            return [uploadedWav.id];
        }
        if (isVideoMedia(file.type, file.name)) {
            const frames = await extractVideoFrameFiles(file);
            const ids: string[] = [];
            for (const frame of frames) {
                const uploadedFrame = await fileApi.upload(frame);
                ids.push(uploadedFrame.id);
            }
            derivedIdsByLocalId.set(localId, ids);
            if (ids.length > 0) {
                return ids;
            }
        }
    } catch {
        // 浏览器端派生媒体失败时退回原文件，由后端按模型能力附注说明
    }
    return [uploadedId];
}

function attachmentKind(contentType: string): string {
    if (contentType.startsWith("image/")) {
        return "image";
    }
    if (contentType === "application/pdf") {
        return "document";
    }
    return "file";
}
