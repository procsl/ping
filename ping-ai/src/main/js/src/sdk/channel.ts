export type ChannelResponse = {
    responseId: string;
    path: string;
    headers: Record<string, unknown>;
    body: unknown;
};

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

    close(): void;
}
