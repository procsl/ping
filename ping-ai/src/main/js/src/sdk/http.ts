export type FetchLike = typeof globalThis.fetch;

export interface HttpClientOptions {
    baseUrl?: string;
    fetch?: FetchLike;
}

export type JsonRequester = <T>(path: string, init?: RequestInit) => Promise<T>;

export class SessionApiError extends Error {
    readonly status: number;
    readonly code?: string;

    constructor(status: number, message: string, code?: string) {
        super(message);
        this.name = "SessionApiError";
        this.status = status;
        this.code = code;
    }
}

export function createJsonRequester(options: HttpClientOptions = {}): JsonRequester {
    const baseUrl = options.baseUrl ?? "";
    const send = options.fetch ?? globalThis.fetch.bind(globalThis);

    return async <T>(path: string, init?: RequestInit): Promise<T> => {
        const response = await sendRequest(send, resolveUrl(baseUrl, path), init);
        if (!response.ok) {
            const body = await readBody(response);
            throw new SessionApiError(
                response.status,
                errorMessage(body, response.statusText, response.status),
                errorCode(body),
            );
        }
        if (response.status === 204) {
            return undefined as T;
        }
        return await response.json() as T;
    };
}

async function sendRequest(send: FetchLike,
                           url: string,
                           init?: RequestInit): Promise<Response> {
    const headers = new Headers(init?.headers);
    if (init?.body !== undefined && !headers.has("Content-Type")) {
        headers.set("Content-Type", "application/json");
    }
    try {
        return await send(url, {...init, headers});
    } catch (error) {
        throw new SessionApiError(0, error instanceof Error ? error.message : String(error));
    }
}

function resolveUrl(baseUrl: string, path: string): string {
    if (!baseUrl) {
        return path;
    }
    return `${baseUrl.replace(/\/+$/, "")}/${path.replace(/^\/+/, "")}`;
}

async function readBody(response: Response): Promise<unknown> {
    const text = await response.text();
    if (!text) {
        return undefined;
    }
    try {
        return JSON.parse(text);
    } catch {
        return text;
    }
}

function errorMessage(body: unknown, statusText: string, status: number): string {
    if (typeof body === "string" && body !== "") {
        return body;
    }
    if (isRecord(body)) {
        const message = body.error_message ?? body.message;
        if (typeof message === "string" && message !== "") {
            return message;
        }
    }
    return statusText || `HTTP ${status}`;
}

function errorCode(body: unknown): string | undefined {
    return isRecord(body) && typeof body.error_code === "string"
        ? body.error_code : undefined;
}

function isRecord(value: unknown): value is Record<string, unknown> {
    return typeof value === "object" && value !== null && !Array.isArray(value);
}
