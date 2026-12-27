import { createJsonRequester, type HttpClientOptions, type JsonRequester } from "./http";
import type { Channel } from "./channel";

export type WorkspaceItem = {
    id: string;
    name: string;
    type: "local" | "ssh" | string;
    config: Record<string, unknown>;
};

export type ProxyProfileInput = {
    id: string;
    name: string;
    type: "http" | "socks5" | string;
    host: string;
    port: number;
    username?: string | null;
    password?: string | null;
};

export type ProxyProfileView = {
    id: string;
    name: string;
    type: string;
    host: string;
    port: number;
    username?: string | null;
    hasPassword: boolean;
};

export type SshProfileInput = {
    id: string;
    name: string;
    host: string;
    port: number;
    username: string;
    authType: "password" | "private_key" | string;
    password?: string | null;
    privateKeyPath?: string | null;
    certificatePath?: string | null;
    keyPassphrase?: string | null;
    proxyId?: string | null;
    jumpSshId?: string | null;
    hostKeyChecking?: string | null;
    knownHostsPath?: string | null;
    hostKeyFingerprint?: string | null;
    allowShell?: boolean | null;
    connectTimeoutMs?: number | null;
};

export type SshProfileView = {
    id: string;
    name: string;
    host: string;
    port: number;
    username: string;
    authType: string;
    privateKeyPath?: string | null;
    certificatePath?: string | null;
    proxyId?: string | null;
    jumpSshId?: string | null;
    hostKeyChecking: string;
    knownHostsPath: string;
    hostKeyFingerprint?: string | null;
    allowShell: boolean;
    connectTimeoutMs: number;
    hasPassword: boolean;
    hasKeyPassphrase: boolean;
};

export type WorkspaceCatalogView = {
    items: WorkspaceItem[];
    defaultId: string;
    sshProfiles: SshProfileView[];
    proxies: ProxyProfileView[];
};

export type WorkspaceTestInput = {
    kind: "proxy" | "ssh" | "workspace";
    id?: string | null;
    ssh?: SshProfileInput | null;
    proxy?: ProxyProfileInput | null;
    workspace?: WorkspaceItem | null;
};

export type WorkspaceTestResult = {
    success: boolean;
    message: string;
    latencyMs: number;
};

export interface WorkspaceApi {
    findCatalog(): Promise<WorkspaceCatalogView>;
    saveProxies(items: ProxyProfileInput[]): Promise<WorkspaceCatalogView>;
    saveSshProfiles(items: SshProfileInput[]): Promise<WorkspaceCatalogView>;
    saveDefinitions(items: WorkspaceItem[], defaultId?: string | null): Promise<WorkspaceCatalogView>;
    testConnection(input: WorkspaceTestInput): Promise<WorkspaceTestResult>;
}

export type WorkspaceApiOptions = HttpClientOptions & {
    transport?: Pick<Channel, "request">;
};

const ROOT = "/v1/ai/workspaces";

export function createWorkspaceApi(options: WorkspaceApiOptions = {}): WorkspaceApi {
    const transport = options.transport;
    const httpRequest = createJsonRequester(options);
    const request: JsonRequester = transport
        ? async <T>(path: string, init?: RequestInit): Promise<T> => {
            const method = init?.method ?? "GET";
            const body = typeof init?.body === "string" ? JSON.parse(init.body) : init?.body;
            return await transport.request(method, path, body) as T;
        }
        : httpRequest;

    const findCatalog = async (): Promise<WorkspaceCatalogView> => {
        const wire = await request<WireCatalog>(ROOT);
        return toCatalog(wire);
    };

    return {
        findCatalog,
        async saveProxies(items) {
            const wire = await request<WireCatalog>(`${ROOT}/ssh-proxies`, {
                method: "PUT",
                body: JSON.stringify({items: items.map(toProxyBody)}),
            });
            return toCatalog(wire);
        },
        async saveSshProfiles(items) {
            const wire = await request<WireCatalog>(`${ROOT}/ssh-configs`, {
                method: "PUT",
                body: JSON.stringify({items: items.map(toSshBody)}),
            });
            return toCatalog(wire);
        },
        async saveDefinitions(items, defaultId) {
            const wire = await request<WireCatalog>(`${ROOT}/definitions`, {
                method: "PUT",
                body: JSON.stringify({
                    items: items.map(toWorkspaceItemBody),
                    default_id: defaultId ?? null,
                }),
            });
            return toCatalog(wire);
        },
        async testConnection(input) {
            const wire = await request<WireTestResult>(`${ROOT}/test`, {
                method: "POST",
                body: JSON.stringify({
                    kind: input.kind,
                    id: input.id ?? null,
                    ssh: input.ssh ? toSshBody(input.ssh) : null,
                    proxy: input.proxy ? toProxyBody(input.proxy) : null,
                    workspace: input.workspace ? toWorkspaceItemBody(input.workspace) : null,
                }),
            });
            return {
                success: wire.success === true,
                message: wire.message ?? "",
                latencyMs: wire.latency_ms ?? 0,
            };
        },
    };
}

function toProxyBody(item: ProxyProfileInput) {
    return {
        id: item.id,
        name: item.name,
        type: item.type,
        host: item.host,
        port: item.port,
        username: item.username ?? null,
        password: item.password ?? null,
    };
}

function toSshBody(item: SshProfileInput) {
    return {
        id: item.id,
        name: item.name,
        host: item.host,
        port: item.port,
        username: item.username,
        auth_type: item.authType,
        password: item.password ?? null,
        private_key_path: item.privateKeyPath ?? null,
        certificate_path: item.certificatePath ?? null,
        key_passphrase: item.keyPassphrase ?? null,
        proxy_id: item.proxyId ?? null,
        jump_ssh_id: item.jumpSshId ?? null,
        host_key_checking: item.hostKeyChecking ?? "strict",
        known_hosts_path: item.knownHostsPath ?? null,
        host_key_fingerprint: item.hostKeyFingerprint ?? null,
        allow_shell: item.allowShell ?? true,
        connect_timeout_ms: item.connectTimeoutMs ?? 10000,
    };
}

function toWorkspaceItemBody(item: WorkspaceItem) {
    const root = item.config.root == null ? "" : String(item.config.root);
    const sshId = item.config.ssh_id ?? item.config.sshId;
    return {
        id: item.id,
        name: item.name,
        type: item.type,
        config: item.type === "ssh"
            ? {root, ssh_id: sshId == null ? null : String(sshId)}
            : {root},
    };
}

function toCatalog(wire: WireCatalog): WorkspaceCatalogView {
    return {
        items: (wire.items ?? []).map(item => ({
            id: item.id,
            name: item.name,
            type: item.type,
            config: {...(item.config ?? {})},
        })),
        defaultId: wire.default_id ?? "",
        sshProfiles: (wire.ssh_profiles ?? []).map(item => ({
            id: item.id,
            name: item.name,
            host: item.host,
            port: item.port,
            username: item.username,
            authType: item.auth_type,
            privateKeyPath: item.private_key_path ?? null,
            certificatePath: item.certificate_path ?? null,
            proxyId: item.proxy_id ?? null,
            jumpSshId: item.jump_ssh_id ?? null,
            hostKeyChecking: item.host_key_checking ?? "strict",
            knownHostsPath: item.known_hosts_path ?? "",
            hostKeyFingerprint: item.host_key_fingerprint ?? null,
            allowShell: item.allow_shell !== false,
            connectTimeoutMs: item.connect_timeout_ms ?? 10000,
            hasPassword: item.has_password === true,
            hasKeyPassphrase: item.has_key_passphrase === true,
        })),
        proxies: (wire.proxies ?? []).map(item => ({
            id: item.id,
            name: item.name,
            type: item.type,
            host: item.host,
            port: item.port,
            username: item.username ?? null,
            hasPassword: item.has_password === true,
        })),
    };
}

type WireWorkspaceItem = { id: string; name: string; type: string; config?: Record<string, unknown> };
type WireProxy = {
    id: string; name: string; type: string; host: string; port: number;
    username?: string | null; has_password?: boolean;
};
type WireSsh = {
    id: string; name: string; host: string; port: number; username: string;
    auth_type: string; private_key_path?: string | null; certificate_path?: string | null;
    proxy_id?: string | null; jump_ssh_id?: string | null; host_key_checking: string;
    known_hosts_path: string; host_key_fingerprint?: string | null; allow_shell: boolean;
    connect_timeout_ms: number; has_password?: boolean; has_key_passphrase?: boolean;
};
type WireCatalog = {
    items?: WireWorkspaceItem[];
    default_id?: string;
    ssh_profiles?: WireSsh[];
    proxies?: WireProxy[];
};
type WireTestResult = { success: boolean; message?: string; latency_ms?: number };
