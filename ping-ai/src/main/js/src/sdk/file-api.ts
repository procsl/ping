import {SessionApiError, type HttpClientOptions} from "./http";

export type UploadedFile = {
    id: string;
    name: string;
    contentType: string;
    size: number;
    sha256: string;
    createdAt: string;
};

export interface FileApi {
    upload(file: File, signal?: AbortSignal): Promise<UploadedFile>;
    metadata(id: string): Promise<UploadedFile>;
    remove(id: string): Promise<void>;
    url(id: string, download?: boolean): string;
}

export function createFileApi(options: HttpClientOptions = {}): FileApi {
    const baseUrl = options.baseUrl ?? "";
    const send = options.fetch ?? globalThis.fetch.bind(globalThis);

    const root = `${baseUrl.replace(/\/+$/, "")}/v1/ai/files`;

    return {
        async upload(file, signal) {
            const form = new FormData();
            form.append("file", file, file.name);
            let response: Response;
            try {
                response = await send(root, {method: "POST", body: form, signal});
            } catch (error) {
                throw new SessionApiError(0, error instanceof Error ? error.message : String(error));
            }
            if (!response.ok) {
                throw await toError(response);
            }
            return toUploadedFile(await response.json());
        },
        async metadata(id) {
            const response = await send(`${root}/${encodeURIComponent(id)}/metadata`);
            if (!response.ok) {
                throw await toError(response);
            }
            return toUploadedFile(await response.json());
        },
        async remove(id) {
            const response = await send(`${root}/${encodeURIComponent(id)}`, {method: "DELETE"});
            if (!response.ok) {
                throw await toError(response);
            }
        },
        url(id, download = false) {
            return fileContentUrl(id, download, baseUrl);
        },
    };
}

export function fileContentUrl(id: string, download = false, baseUrl = ""): string {
    const prefix = baseUrl.replace(/\/+$/, "");
    return `${prefix}/v1/ai/files/${encodeURIComponent(id)}${download ? "?download=true" : ""}`;
}

async function toError(response: Response): Promise<SessionApiError> {
    let body: unknown;
    try {
        body = await response.json();
    } catch {
        body = undefined;
    }
    const record = body && typeof body === "object" ? body as Record<string, unknown> : {};
    const message = typeof record.error_message === "string" && record.error_message
        ? record.error_message : `${response.status} ${response.statusText}`;
    const code = typeof record.error_code === "string" ? record.error_code : undefined;
    return new SessionApiError(response.status, message, code);
}

function toUploadedFile(raw: unknown): UploadedFile {
    const value = raw as Record<string, unknown>;
    return {
        id: String(value.id),
        name: String(value.name ?? "file"),
        contentType: String(value.content_type ?? "application/octet-stream"),
        size: Number(value.size ?? 0),
        sha256: String(value.sha256 ?? ""),
        createdAt: String(value.created_at ?? ""),
    };
}
