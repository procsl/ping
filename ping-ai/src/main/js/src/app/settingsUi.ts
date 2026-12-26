import type { SessionUpdateInput, ToolConfigView } from "../sdk";

export type SessionUpdateSource = {
    agentId: number | null;
    modelId?: number | null;
    modelName?: string | null;
    reasoningEffort?: string | null;
    toolConfirmations?: Record<string, boolean>;
};

export function sessionToolOverrides(
    tools: ToolConfigView[],
    confirmations: Record<string, boolean>,
): Record<string, boolean> {
    const overrides: Record<string, boolean> = {};
    for (const tool of tools) {
        const value = confirmations[tool.name] ?? tool.requiresConfirmation;
        if (value !== tool.requiresConfirmation) {
            overrides[tool.name] = value;
        }
    }
    return overrides;
}

export function toolToggleUpdate(tool: ToolConfigView): Record<string, boolean> {
    return {[tool.name]: !tool.requiresConfirmation};
}

export function mergeSessionUpdate(
    _current: SessionUpdateSource,
    input: Partial<SessionUpdateInput>,
): SessionUpdateInput {
    const patch: SessionUpdateInput = {};
    if (input.agentId !== undefined) {
        patch.agentId = input.agentId;
    }
    if (input.modelId !== undefined) {
        patch.modelId = input.modelId;
    }
    if (input.modelName !== undefined) {
        patch.modelName = input.modelName;
    }
    if (input.reasoningEffort !== undefined) {
        patch.reasoningEffort = input.reasoningEffort;
    }
    if (input.toolConfirmations !== undefined) {
        patch.toolConfirmations = input.toolConfirmations;
    }
    if (input.title !== undefined) {
        patch.title = input.title;
    }
    if (input.archived !== undefined) {
        patch.archived = input.archived;
    }
    return patch;
}
