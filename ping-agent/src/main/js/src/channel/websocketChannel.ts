import {ChannelRemoteError, ChannelWebSocketHandler, type ChannelWebSocketOptions} from "../../../ts/channel-client";
import {ChannelResponseError, type Channel, type ChannelConnectionState, type ChannelResponse} from "../sdk/channel";

export class WebSocketChannel implements Channel {

    private readonly handler: ChannelWebSocketHandler;

    constructor(url: string, protocols?: string | string[],
                options?: ChannelWebSocketOptions) {
        this.handler = new ChannelWebSocketHandler(url, protocols, options);
    }

    open(): Promise<void> {
        return this.handler.open();
    }

    async request(method: string,
                  path: string,
                  body?: unknown,
                  headers?: Record<string, string>): Promise<unknown> {
        try {
            return await this.handler.requester().request(method, path, body, headers);
        } catch (error) {
            throw wrapRemoteError(error);
        }
    }

    async *stream(method: string,
                  path: string,
                  body?: unknown,
                  headers?: Record<string, string>): AsyncGenerator<ChannelResponse> {
        try {
            for await (const frame of this.handler.requester().stream(
                method, path, body, headers)) {
                yield {
                    responseId: frame.response_id,
                    path: frame.path,
                    headers: frame.headers,
                    body: frame.body,
                };
            }
        } catch (error) {
            throw wrapRemoteError(error);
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

function wrapRemoteError(error: unknown): unknown {
    if (error instanceof ChannelRemoteError) {
        return new ChannelResponseError(error.statusCode, error.message, error.code);
    }
    return error;
}
