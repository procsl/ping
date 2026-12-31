import type { Channel } from "../sdk/channel";
import { SessionManager, type SessionManagerOptions } from "../sdk/session-manager";
import type { SessionApi } from "../sdk/session-api";

export class ThreadSessionPool {
    private readonly byLocalId = new Map<string, SessionManager>();
    private readonly localIdByRemoteId = new Map<string, string>();
    private readonly api: SessionApi;
    private readonly channel: Channel;

    constructor(options: { api: SessionApi; channel: Channel }) {
        this.api = options.api;
        this.channel = options.channel;
    }

    getForThread(localThreadId: string): SessionManager {
        let sdk = this.byLocalId.get(localThreadId);
        if (!sdk) {
            const options: SessionManagerOptions = {api: this.api, channel: this.channel, ownsChannel: false};
            sdk = new SessionManager(options);
            this.byLocalId.set(localThreadId, sdk);
        }
        return sdk;
    }

    bindRemote(localThreadId: string, remoteId: string): void {
        this.localIdByRemoteId.set(remoteId, localThreadId);
        const sdk = this.getForThread(localThreadId);
        if (sdk.getSnapshot().sessionId !== remoteId) {
            void sdk.loadSession(remoteId).catch(() => undefined);
        }
    }

    dispose(): void {
        for (const sdk of new Set(this.byLocalId.values())) {
            sdk.close();
        }
        this.byLocalId.clear();
        this.localIdByRemoteId.clear();
    }
}
