import {ChannelWebSocketHandler, type ChannelWebSocketOptions} from "../../../ts/channel-client";
import type {Channel, ChannelConnectionState, ChannelResponse} from "../sdk";

export class WebSocketChannel implements Channel {

    private readonly handler: ChannelWebSocketHandler;

    constructor(url: string, protocols?: string | string[],
                options?: ChannelWebSocketOptions) {
        this.handler = new ChannelWebSocketHandler(url, protocols, options);
    }

    open(): Promise<void> {
        return this.handler.open();
    }

    request(method: string,
            path: string,
            body?: unknown,
            headers?: Record<string, string>): Promise<unknown> {
        return this.handler.requester().request(method, path, body, headers);
    }

    async *stream(method: string,
                  path: string,
                  body?: unknown,
                  headers?: Record<string, string>): AsyncIterable<ChannelResponse> {
        for await (const frame of this.handler.requester().stream(
            method, path, body, headers)) {
            yield {
                responseId: frame.response_id,
                path: frame.path,
                headers: frame.headers,
                body: frame.body,
            };
        }
    }

    onConnectionChange(
        listener: (state: ChannelConnectionState, attempt: number) => void,
    ): () => void {
        return this.handler.onConnectionStateChange(listener);
    }

    close(): void {
        this.handler.close();
    }
}
