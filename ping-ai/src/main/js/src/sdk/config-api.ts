import { createJsonRequester, type HttpClientOptions } from "./http";
import type {
    AgentConfigInput,
    AgentConfigView,
    ModelConfigInput,
    ModelConfigView,
    ProviderCatalogGroup,
    ProviderModelsInput,
    ProviderModelView,
    ToolConfigView,
} from "./types";

export interface ConfigApi {
    findModels(): Promise<ModelConfigView[]>;

    fetchProviderModels(
        input: ProviderModelsInput,
    ): Promise<ProviderModelView[]>;

    fetchModelCatalog(refresh?: boolean): Promise<ProviderCatalogGroup[]>;

    findTools(): Promise<ToolConfigView[]>;

    updateTools(tools: Record<string, boolean>): Promise<ToolConfigView[]>;

    createModel(input: ModelConfigInput): Promise<ModelConfigView>;

    updateModel(id: number, input: ModelConfigInput): Promise<ModelConfigView>;

    deleteModel(id: number): Promise<void>;

    findAgents(): Promise<AgentConfigView[]>;

    createAgent(input: AgentConfigInput): Promise<AgentConfigView>;

    updateAgent(id: number, input: AgentConfigInput): Promise<AgentConfigView>;

    deleteAgent(id: number): Promise<void>;
}

export type ConfigApiOptions = HttpClientOptions;

const MODEL_ROOT = "/v1/ai/model-configs";
const AGENT_ROOT = "/v1/ai/agent-configs";
const TOOL_ROOT = "/v1/ai/tool-configs";

export function createConfigApi(options: ConfigApiOptions = {}): ConfigApi {
    const request = createJsonRequester(options);

    return {
        async findModels() {
            const wire = await request<WireModelConfig[]>(MODEL_ROOT);
            return wire.map(toModelConfigView);
        },
        async fetchProviderModels(input) {
            const wire = await request<WireProviderModel[]>(
                `${MODEL_ROOT}/models`,
                {
                    method: "POST",
                    body: JSON.stringify({
                        base_url: input.baseUrl,
                        api_key: input.apiKey ?? "",
                        config_id: input.configId ?? null,
                    }),
                },
            );
            return wire.map(toProviderModelView);
        },
        async fetchModelCatalog(refresh = false) {
            const wire = await request<WireCatalogGroup[]>(
                `${MODEL_ROOT}/catalog${refresh ? "?refresh=true" : ""}`,
            );
            return wire.map((item) => ({
                configId: item.config_id,
                providerName: item.provider_name,
                baseUrl: item.base_url,
                defaultModel: item.default_model,
                error: item.error ?? null,
                models: (item.models ?? []).map(toProviderModelView),
            }));
        },
        async findTools() {
            const wire = await request<WireToolConfig[]>(TOOL_ROOT);
            return wire.map(toToolConfigView);
        },
        async updateTools(tools) {
            const wire = await request<WireToolConfig[]>(TOOL_ROOT, {
                method: "PUT",
                body: JSON.stringify({ tools }),
            });
            return wire.map(toToolConfigView);
        },
        async createModel(input) {
            const wire = await request<WireModelConfig>(MODEL_ROOT, {
                method: "POST",
                body: JSON.stringify(toModelBody(input)),
            });
            return toModelConfigView(wire);
        },
        async updateModel(id, input) {
            const wire = await request<WireModelConfig>(`${MODEL_ROOT}/${id}`, {
                method: "PUT",
                body: JSON.stringify(toModelBody(input)),
            });
            return toModelConfigView(wire);
        },
        async deleteModel(id) {
            await request<void>(`${MODEL_ROOT}/${id}`, { method: "DELETE" });
        },
        async findAgents() {
            const wire = await request<WireAgentConfig[]>(AGENT_ROOT);
            return wire.map(toAgentConfigView);
        },
        async createAgent(input) {
            const wire = await request<WireAgentConfig>(AGENT_ROOT, {
                method: "POST",
                body: JSON.stringify(toAgentBody(input)),
            });
            return toAgentConfigView(wire);
        },
        async updateAgent(id, input) {
            const wire = await request<WireAgentConfig>(`${AGENT_ROOT}/${id}`, {
                method: "PUT",
                body: JSON.stringify(toAgentBody(input)),
            });
            return toAgentConfigView(wire);
        },
        async deleteAgent(id) {
            await request<void>(`${AGENT_ROOT}/${id}`, { method: "DELETE" });
        },
    };
}

type WireToolConfig = {
    name: string;
    description?: string;
    default_requires_confirmation?: boolean;
    requires_confirmation?: boolean;
};

type WireProviderModel = {
    id: string;
    name?: string;
    owned_by?: string | null;
    context_window?: number | null;
    input_modalities?: string[] | null;
    reasoning?: boolean | null;
    reasoning_efforts?: string[] | null;
    tool_call?: boolean | null;
    free?: boolean | null;
    has_capability_metadata?: boolean;
};

type WireCatalogGroup = {
    config_id: number;
    provider_name: string;
    base_url: string;
    default_model: string;
    error?: string | null;
    models?: WireProviderModel[];
};

function toProviderModelView(wire: WireProviderModel): ProviderModelView {
    return {
        id: wire.id,
        name: wire.name ?? wire.id,
        ownedBy: wire.owned_by ?? null,
        contextWindow: wire.context_window ?? null,
        inputModalities: wire.input_modalities ?? null,
        reasoning: wire.reasoning ?? null,
        reasoningEfforts: wire.reasoning_efforts ?? null,
        toolCall: wire.tool_call ?? null,
        free: wire.free ?? null,
        hasCapabilityMetadata: wire.has_capability_metadata === true,
    };
}

type WireModelConfig = {
    id: number;
    name: string;
    base_url: string;
    model: string;
    temperature?: number | null;
    api_key_masked?: string;
    has_api_key?: boolean;
    created_at: string;
    updated_at: string;
};

type WireAgentConfig = {
    id: number;
    name: string;
    avatar?: string;
    system_prompt?: string;
    model_id?: number | null;
    default_agent?: boolean;
    created_at: string;
    updated_at: string;
};

function toModelBody(input: ModelConfigInput) {
    return {
        name: input.name,
        base_url: input.baseUrl,
        api_key: input.apiKey ?? "",
        model: input.model,
        temperature: input.temperature ?? null,
    };
}

function toAgentBody(input: AgentConfigInput) {
    return {
        name: input.name,
        avatar: input.avatar,
        system_prompt: input.systemPrompt,
        model_id: input.modelId ?? null,
        default_agent: input.defaultAgent,
    };
}

function toToolConfigView(wire: WireToolConfig): ToolConfigView {
    return {
        name: wire.name,
        description: wire.description ?? "",
        defaultRequiresConfirmation:
            wire.default_requires_confirmation === true,
        requiresConfirmation: wire.requires_confirmation === true,
    };
}

function toModelConfigView(wire: WireModelConfig): ModelConfigView {
    return {
        id: wire.id,
        name: wire.name,
        baseUrl: wire.base_url,
        model: wire.model,
        temperature: wire.temperature ?? null,
        apiKeyMasked: wire.api_key_masked ?? "",
        hasApiKey: wire.has_api_key === true,
        createdAt: wire.created_at,
        updatedAt: wire.updated_at,
    };
}

function toAgentConfigView(wire: WireAgentConfig): AgentConfigView {
    return {
        id: wire.id,
        name: wire.name,
        avatar: wire.avatar ?? "",
        systemPrompt: wire.system_prompt ?? "",
        modelId: wire.model_id ?? null,
        defaultAgent: wire.default_agent === true,
        createdAt: wire.created_at,
        updatedAt: wire.updated_at,
    };
}
