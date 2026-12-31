import {createJsonRequester, type HttpClientOptions} from "./http";

export type SettingDefinitionView = {
    key: string;
    valueType: string;
    description: string;
    defaultValue: unknown;
};

export type SettingScopeView = {
    name: string;
    sortOrder: number;
    description: string;
};

export type SettingScopeRef = {
    name: string;
    id: string;
};

export type SettingResolvedView = {
    values: Record<string, unknown>;
    sources: Record<string, string>;
};

export type SettingValuesView = {
    scope: SettingScopeRef;
    values: Record<string, unknown>;
};

export type SettingValuesPatch = {
    values?: Record<string, unknown>;
    clear?: string[];
};

export type SettingsApiOptions = HttpClientOptions & {
    namespace?: string;
};

export interface SettingsApi {
    findDefinitions(): Promise<SettingDefinitionView[]>;

    findScopes(): Promise<SettingScopeView[]>;

    resolve(scopes: SettingScopeRef[]): Promise<SettingResolvedView>;

    findValues(scope: SettingScopeRef): Promise<SettingValuesView>;

    patchValues(scope: SettingScopeRef, patch: SettingValuesPatch): Promise<SettingValuesView>;

    putValue(scope: SettingScopeRef, key: string, value: unknown): Promise<SettingValuesView>;

    deleteValue(scope: SettingScopeRef, key: string): Promise<void>;
}

const DEFAULT_NAMESPACE = "ai";

export function createSettingsApi(options: SettingsApiOptions = {}): SettingsApi {
    const request = createJsonRequester(options);
    const namespace = options.namespace ?? DEFAULT_NAMESPACE;
    const root = `/v1/ai/settings/${encodeURIComponent(namespace)}`;

    return {
        async findDefinitions() {
            const wire = await request<WireDefinition[]>(`${root}/definitions`);
            return wire.map(item => ({
                key: item.key,
                valueType: item.value_type,
                description: item.description,
                defaultValue: item.default_value ?? null,
            }));
        },
        async findScopes() {
            const wire = await request<WireScope[]>(`${root}/scopes`);
            return wire.map(item => ({
                name: item.name,
                sortOrder: item.sort_order,
                description: item.description ?? "",
            }));
        },
        async resolve(scopes) {
            const params = new URLSearchParams();
            for (const scope of scopes) {
                params.append("scope", scope.name);
                params.append("scope_id", scope.id);
            }
            const query = params.toString();
            const wire = await request<WireResolvedView>(
                `${root}/resolved-values${query ? `?${query}` : ""}`,
            );
            return {
                values: wire.values ?? {},
                sources: wire.sources ?? {},
            };
        },
        async findValues(scope) {
            const wire = await request<WireValuesView>(
                `${scopeValuesPath(root, scope.name)}?scope_id=${encodeURIComponent(scope.id)}`,
            );
            return toValuesView(wire);
        },
        async patchValues(scope, patch) {
            const wire = await request<WireValuesView>(
                `${scopeValuesPath(root, scope.name)}?scope_id=${encodeURIComponent(scope.id)}`,
                {
                    method: "PATCH",
                    body: JSON.stringify({
                        ...(patch.values !== undefined ? {values: patch.values} : {}),
                        ...(patch.clear !== undefined ? {clear: patch.clear} : {}),
                    }),
                },
            );
            return toValuesView(wire);
        },
        async putValue(scope, key, value) {
            const wire = await request<WireValuesView>(
                `${scopeValuesPath(root, scope.name)}/${encodeURIComponent(key)}?scope_id=${encodeURIComponent(scope.id)}`,
                {
                    method: "PUT",
                    body: JSON.stringify({value}),
                },
            );
            return toValuesView(wire);
        },
        async deleteValue(scope, key) {
            await request<void>(
                `${scopeValuesPath(root, scope.name)}/${encodeURIComponent(key)}?scope_id=${encodeURIComponent(scope.id)}`,
                {method: "DELETE"},
            );
        },
    };
}

function scopeValuesPath(root: string, scope: string): string {
    return `${root}/scopes/${encodeURIComponent(scope)}/values`;
}

type WireDefinition = {
    key: string;
    value_type: string;
    description: string;
    default_value?: unknown;
};

type WireScope = {
    name: string;
    sort_order: number;
    description?: string | null;
};

type WireScopeRef = {
    name: string;
    id?: string | null;
};

type WireResolvedView = {
    values?: Record<string, unknown>;
    sources?: Record<string, string>;
};

type WireValuesView = {
    scope: WireScopeRef;
    values?: Record<string, unknown>;
};

function toValuesView(wire: WireValuesView): SettingValuesView {
    return {
        scope: {name: wire.scope.name, id: wire.scope.id ?? ""},
        values: wire.values ?? {},
    };
}
