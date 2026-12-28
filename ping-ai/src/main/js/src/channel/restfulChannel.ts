import {ChannelResponseError, type Channel, type ChannelConnectionState, type ChannelResponse} from "../sdk/channel";

export type RestfulChannelOptions = {
    baseUrl?: string;
    fetch?: typeof globalThis.fetch;
};

let sequence = 0;

export class RestfulChannel implements Channel {

    private readonly baseUrl: string;
    private readonly fetchImpl: typeof globalThis.fetch;

    constructor(options: RestfulChannelOptions = {}) {
        this.baseUrl = (options.baseUrl ?? "").replace(/\/+$/, "");
        this.fetchImpl = options.fetch ?? globalThis.fetch.bind(globalThis);
    }

    async open(): Promise<void> {
    }

    async request(method: string,
                  path: string,
                  body?: unknown,
                  headers?: Record<string, string>): Promise<unknown> {
        const upperMethod = method.toUpperCase();
        const requestHeaders = new Headers(headers);
        requestHeaders.set("Accept", "application/json");
        const hasBody = body !== undefined && upperMethod !== "GET" && upperMethod !== "HEAD";
        if (hasBody && !requestHeaders.has("Content-Type")) {
            requestHeaders.set("Content-Type", "application/json");
        }

        const response = await this.send(`${this.baseUrl}${path}`, {
            method: upperMethod,
            headers: requestHeaders,
            ...(hasBody ? {body: JSON.stringify(body)} : {}),
        });
        const text = await response.text();
        if (!response.ok) {
            throw toResponseError(response.status, text);
        }
        if (!text || response.status === 204) {
            return undefined;
        }
        try {
            return JSON.parse(text) as unknown;
        } catch {
            return text;
        }
    }

    async *stream(method: string,
                  path: string,
                  body?: unknown,
                  headers?: Record<string, string>): AsyncGenerator<ChannelResponse> {
        const upperMethod = method.toUpperCase();
        const requestHeaders = new Headers(headers);
        requestHeaders.set("Accept", "text/event-stream, application/x-ndjson;q=0.9");
        const hasBody = body !== undefined && upperMethod !== "GET" && upperMethod !== "HEAD";
        if (hasBody) {
            requestHeaders.set("Content-Type", "application/json");
        }

        const response = await this.send(`${this.baseUrl}${path}`, {
            method: upperMethod,
            headers: requestHeaders,
            ...(hasBody ? {body: JSON.stringify(body)} : {}),
        });
        if (!response.ok) {
            const text = await response.text();
            throw toResponseError(response.status, text);
        }
        if (!response.body) {
            yield finalFrame(path);
            return;
        }

        const contentType = (response.headers.get("content-type") ?? "").toLowerCase();
        if (contentType.includes("application/json") && !contentType.includes("event-stream")) {
            const text = await response.text();
            if (text) {
                yield dataFrame(path, parseJson(text));
            }
            yield finalFrame(path);
            return;
        }

        let eventName: string | undefined;
        let dataLines: string[] = [];
        const flushEvent = (): ChannelResponse | null => {
            if (dataLines.length === 0) {
                eventName = undefined;
                return null;
            }
            const payload = dataLines.join("\n");
            dataLines = [];
            const eventType = eventName;
            eventName = undefined;
            return dataFrame(path, parseJson(payload), eventType);
        };

        for await (const line of lines(response.body)) {
            if (contentType.includes("text/event-stream")) {
                if (line === "") {
                    const frame = flushEvent();
                    if (frame) {
                        yield frame;
                    }
                    continue;
                }
                if (line.startsWith(":")) {
                    continue;
                }
                if (line.startsWith("data:")) {
                    dataLines.push(line.slice(5).replace(/^ /, ""));
                } else if (line.startsWith("event:")) {
                    eventName = line.slice(6).trim() || undefined;
                }
            } else if (line.trim() !== "") {
                yield dataFrame(path, parseJson(line));
            }
        }
        const last = flushEvent();
        if (last) {
            yield last;
        }
        yield finalFrame(path);
    }

    onConnectionChange(listener: (state: ChannelConnectionState, attempt: number) => void): () => void {
        listener("connected", 0);
        return () => undefined;
    }

    close(): void {
    }

    private async send(url: string, init: RequestInit): Promise<Response> {
        return await this.fetchImpl(url, init);
    }
}

async function* lines(stream: ReadableStream<Uint8Array>): AsyncGenerator<string> {
    const reader = stream.getReader();
    const decoder = new TextDecoder();
    let buffer = "";
    try {
        while (true) {
            const {done, value} = await reader.read();
            if (done) {
                buffer += decoder.decode();
                break;
            }
            buffer += decoder.decode(value, {stream: true});
            let newline = buffer.indexOf("\n");
            while (newline >= 0) {
                const line = buffer.slice(0, newline).replace(/\r$/, "");
                buffer = buffer.slice(newline + 1);
                yield line;
                newline = buffer.indexOf("\n");
            }
        }
        if (buffer !== "") {
            yield buffer.replace(/\r$/, "");
        }
    } finally {
        try {
            await reader.cancel();
        } catch {
        }
        reader.releaseLock();
    }
}

function dataFrame(path: string, body: unknown, eventType?: string): ChannelResponse {
    return {
        responseId: nextId(),
        path,
        headers: {
            status_code: 200,
            is_final: false,
            ...(eventType ? {event_type: eventType} : {}),
        },
        body,
    };
}

function finalFrame(path: string): ChannelResponse {
    return {
        responseId: nextId(),
        path,
        headers: {status_code: 200, is_final: true, event_type: "complete"},
        body: null,
    };
}

function toResponseError(status: number, text: string): ChannelResponseError {
    let body: unknown;
    try {
        body = text ? JSON.parse(text) : undefined;
    } catch {
        body = text;
    }
    const record = body && typeof body === "object" ? body as Record<string, unknown> : undefined;
    const rawMessage = record?.error_message ?? record?.message;
    const message = typeof rawMessage === "string" && rawMessage
        ? rawMessage : (typeof body === "string" && body ? body : `HTTP ${status}`);
    const rawCode = record?.error_code;
    return new ChannelResponseError(status, message, typeof rawCode === "string" ? rawCode : undefined);
}

function parseJson(text: string): unknown {
    return JSON.parse(text) as unknown;
}

function nextId(): string {
    sequence++;
    return `rest-${Date.now()}-${sequence}`;
}
