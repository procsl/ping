export type ChannelResponse = {
    responseId: string;
    path: string;
    headers: Record<string, unknown>;
    body: unknown;
};

export type ChannelConnectionState =
    | "connecting"
    | "connected"
    | "reconnecting"
    | "offline"
    | "closed";

export class ChannelResponseError extends Error {
    readonly statusCode: number;
    readonly code?: string;

    constructor(statusCode: number, message: string, code?: string) {
        super(message);
        this.name = "ChannelResponseError";
        this.statusCode = statusCode;
        this.code = code;
    }
}

export interface Channel {
    open(): Promise<void>;

    request(
        method: string,
        path: string,
        body?: unknown,
        headers?: Record<string, string>,
    ): Promise<unknown>;

    stream(
        method: string,
        path: string,
        body?: unknown,
        headers?: Record<string, string>,
    ): AsyncIterable<ChannelResponse>;

    onConnectionChange?(
        listener: (state: ChannelConnectionState, attempt: number) => void,
    ): () => void;

    close(): void;
}
