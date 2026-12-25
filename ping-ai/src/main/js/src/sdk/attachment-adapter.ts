import type {
    AttachmentAdapter,
    CompleteAttachment,
    PendingAttachment,
} from "@assistant-ui/react";
import type {FileApi, UploadedFile} from "./file-api";

export const MEDIA_FILE_ACCEPT = [
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".mp3", ".wav", ".pdf",
    "image/png", "image/jpeg", "image/webp", "image/gif",
    "audio/mp3", "audio/mpeg", "audio/wav", "application/pdf",
].join(",");

type SizedAttachment = CompleteAttachment & {size?: number};

export function createMediaAttachmentAdapter(fileApi: FileApi): AttachmentAdapter {
    const uploadedByLocalId = new Map<string, UploadedFile>();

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
            const complete: SizedAttachment = {
                id: uploaded.id,
                type: attachmentKind(uploaded.contentType),
                name: uploaded.name,
                contentType: uploaded.contentType,
                status: {type: "complete"},
                content: [],
                size: uploaded.size,
            };
            return complete;
        },

        async remove(attachment) {
            const uploaded = uploadedByLocalId.get(attachment.id);
            if (!uploaded) {
                return;
            }
            uploadedByLocalId.delete(attachment.id);
            try {
                await fileApi.remove(uploaded.id);
            } catch {
                // 文件已被引用或网络异常时，仍允许从前端草稿移除
            }
        },
    };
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
