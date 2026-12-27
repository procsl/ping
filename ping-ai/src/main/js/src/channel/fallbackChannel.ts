import {ChannelResponseError, type Channel, type ChannelConnectionState, type ChannelResponse} from "../sdk/channel";

export class FallbackChannel implements Channel {

    private active: Channel;
    private unsubscribe?: () => void;
    private closed = false;

    constructor(private readonly primary: Channel,
                private readonly secondary: Channel) {
        this.active = primary;
        this.unsubscribe = primary.onConnectionChange?.(state => {
            if (!this.closed && state === "connected" && this.active !== primary) {
                this.active = primary;
            }
        });
    }

    async open(): Promise<void> {
        const candidates = this.ordered();
        let lastError: unknown;
        for (const candidate of candidates) {
            try {
                await candidate.open();
                this.active = candidate;
                return;
            } catch (error) {
                lastError = error;
            }
        }
        throw lastError ?? new Error("所有通道均不可用");
    }

    async request(method: string,
                  path: string,
                  body?: unknown,
                  headers?: Record<string, string>): Promise<unknown> {
        const candidates = this.ordered();
        let lastError: unknown;
        for (let index = 0; index < candidates.length; index++) {
            const candidate = candidates[index];
            const hasNext = index + 1 < candidates.length;
            try {
                await candidate.open();
            } catch (error) {
                lastError = error;
                if (hasNext) {
                    continue;
                }
                throw error;
            }
            try {
                const result = await candidate.request(method, path, body, headers);
                this.active = candidate;
                return result;
            } catch (error) {
                lastError = error;
                if (!hasNext || !retryableAfterSend(method, body, error)) {
                    throw error;
                }
            }
        }
        throw lastError;
    }

    async *stream(method: string,
                  path: string,
                  body?: unknown,
                  headers?: Record<string, string>): AsyncGenerator<ChannelResponse> {
        const candidates = this.ordered();
        for (let index = 0; index < candidates.length; index++) {
            const candidate = candidates[index];
            const hasNext = index + 1 < candidates.length;
            try {
                await candidate.open();
            } catch (error) {
                if (hasNext) {
                    continue;
                }
                throw error;
            }

            let delivered = false;
            let retryNext = false;
            try {
                for await (const frame of candidate.stream(method, path, body, headers)) {
                    const headersMap = frame.headers ?? {};
                    const isFinal = headersMap.is_final === true;
                    const status = Number(headersMap.status_code ?? 200);
                    if (isFinal && status >= 400 && !delivered
                            && hasNext && routeUnsupported(status, errorCodeOf(frame.body))) {
                        retryNext = true;
                        break;
                    }
                    if (!isFinal) {
                        delivered = true;
                    }
                    this.active = candidate;
                    yield frame;
                }
                if (retryNext && hasNext) {
                    continue;
                }
                return;
            } catch (error) {
                if (hasNext && !delivered && isRouteError(error)) {
                    continue;
                }
                throw error;
            }
        }
    }

    onConnectionChange(
        listener: (state: ChannelConnectionState, attempt: number) => void,
    ): () => void {
        return this.primary.onConnectionChange?.(listener) ?? (() => undefined);
    }

    close(): void {
        if (this.closed) {
            return;
        }
        this.closed = true;
        this.unsubscribe?.();
        this.unsubscribe = undefined;
        this.primary.close();
        this.secondary.close();
    }

    private ordered(): Channel[] {
        return this.active === this.primary
            ? [this.primary, this.secondary]
            : [this.secondary, this.primary];
    }
}

function retryableAfterSend(method: string, body: unknown, error: unknown): boolean {
    if (isRouteError(error)) {
        return true;
    }
    const upper = method.toUpperCase();
    if (upper === "GET" || upper === "HEAD") {
        return true;
    }
    if (upper !== "PUT") {
        return false;
    }
    const record = body && typeof body === "object" ? body as Record<string, unknown> : {};
    const hasSideEffect = record.cancel !== undefined
        || record.user_message_index !== undefined
        || record.generate_title !== undefined;
    return !hasSideEffect && isTransportError(error);
}

function isRouteError(error: unknown): boolean {
    if (error instanceof ChannelResponseError) {
        return routeUnsupported(error.statusCode, error.code);
    }
    return false;
}

function routeUnsupported(status: number, code?: string): boolean {
    if (status === 405 || status === 501) {
        return true;
    }
    return status === 404 && (!code || code === "NOT_FOUND");
}

function isTransportError(error: unknown): boolean {
    if (error instanceof ChannelResponseError) {
        return error.statusCode === 0;
    }
    return true;
}

function errorCodeOf(body: unknown): string | undefined {
    if (body && typeof body === "object" && "error_code" in body) {
        const code = (body as Record<string, unknown>).error_code;
        return typeof code === "string" ? code : undefined;
    }
    return undefined;
}
