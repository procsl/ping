export const SETTING_KEYS = {
    agentDefaultId: "agent.default_id",
    modelDefaultRef: "model.default_ref",
    reasoningEffort: "runtime.reasoning_effort",
    toolConfirmations: "tools.confirmations",
    permissionRules: "permissions.rules",
    sshProxies: "ssh.proxies",
    sshConfigs: "ssh.configs",
    workspaceItems: "workspaces.items",
    workspaceDefaultId: "workspace.default_id",
    sessionWorkspaceId: "workspace.id",
} as const;

export const GLOBAL_SCOPE = {name: "global", id: ""} as const;

export type PermissionEffect = "allow" | "ask" | "deny";

export type PermissionRuleView = {
    tool: string;
    resource: string;
    effect: PermissionEffect;
};

export type SessionRuntimeDraft = {
    agentId: number | null;
    modelId: number | null;
    modelName: string | null;
    reasoningEffort: string;
};

export const REASONING_EFFORT_OPTIONS = [
    {value: "default", label: "模型默认"},
    {value: "none", label: "关闭思考（none）"},
    {value: "minimal", label: "极简（minimal）"},
    {value: "low", label: "低（low）"},
    {value: "medium", label: "中（medium）"},
    {value: "high", label: "高（high）"},
    {value: "xhigh", label: "极高（xhigh）"},
    {value: "max", label: "最高（max）"},
] as const;

export const PERMISSION_EFFECT_LABELS: Record<PermissionEffect, string> = {
    allow: "允许",
    ask: "询问",
    deny: "拒绝",
};

export function permissionEffectLabel(effect: PermissionEffect): string {
    return PERMISSION_EFFECT_LABELS[effect] ?? effect;
}

export function isPermissionEffect(value: unknown): value is PermissionEffect {
    return value === "allow" || value === "ask" || value === "deny";
}

export function normalizePermissionRule(input: {
    tool?: string | null;
    resource?: string | null;
    effect?: string | null;
}): PermissionRuleView {
    const tool = input.tool?.trim() || "*";
    const resource = input.resource?.trim() || "*";
    const effect = input.effect?.trim().toLowerCase() ?? "ask";
    if (!isPermissionEffect(effect)) {
        throw new Error("权限动作必须是 allow、ask 或 deny");
    }
    return {tool, resource, effect};
}

export function parsePermissionRules(value: unknown): PermissionRuleView[] {
    if (!Array.isArray(value)) {
        return [];
    }
    const rules: PermissionRuleView[] = [];
    for (const item of value) {
        if (typeof item !== "object" || item === null) {
            continue;
        }
        const record = item as Record<string, unknown>;
        const effect = typeof record.effect === "string"
            ? record.effect.trim().toLowerCase() : "";
        if (!isPermissionEffect(effect)) {
            continue;
        }
        rules.push({
            tool: typeof record.tool === "string" && record.tool.trim()
                ? record.tool.trim() : "*",
            resource: typeof record.resource === "string" && record.resource.trim()
                ? record.resource.trim() : "*",
            effect,
        });
    }
    return rules;
}

export function serializePermissionRules(rules: PermissionRuleView[]): Array<{
    tool: string;
    resource: string;
    effect: PermissionEffect;
}> {
    return rules.map(rule => normalizePermissionRule(rule));
}

export function samePermissionRules(
    left: PermissionRuleView[],
    right: PermissionRuleView[],
): boolean {
    return JSON.stringify(serializePermissionRules(left))
        === JSON.stringify(serializePermissionRules(right));
}

export function addPermissionRule(
    rules: PermissionRuleView[],
    input: {tool?: string | null; resource?: string | null; effect?: string | null},
    index?: number | null,
): PermissionRuleView[] {
    const rule = normalizePermissionRule(input);
    const next = [...rules];
    if (typeof index === "number" && index >= 0 && index < next.length) {
        next[index] = rule;
    } else {
        next.push(rule);
    }
    return next;
}

export function removePermissionRule(
    rules: PermissionRuleView[],
    index: number,
): PermissionRuleView[] {
    return rules.filter((_, current) => current !== index);
}

export function parseBooleanMap(value: unknown): Record<string, boolean> {
    if (typeof value !== "object" || value === null || Array.isArray(value)) {
        return {};
    }
    const result: Record<string, boolean> = {};
    for (const [key, item] of Object.entries(value as Record<string, unknown>)) {
        if (typeof item === "boolean") {
            result[key] = item;
        }
    }
    return result;
}

export function parseDefaultModelRef(value: unknown): {
    configId: number | null;
    modelName: string | null;
} {
    if (typeof value !== "object" || value === null || Array.isArray(value)) {
        return {configId: null, modelName: null};
    }
    const record = value as Record<string, unknown>;
    const rawId = record.config_id ?? record.configId;
    const configId = typeof rawId === "number" && Number.isFinite(rawId)
        ? rawId
        : typeof rawId === "string" && rawId.trim() !== "" && Number.isFinite(Number(rawId))
            ? Number(rawId) : null;
    const rawName = record.model_name ?? record.modelName;
    const modelName = typeof rawName === "string" && rawName.trim() !== ""
        ? rawName.trim() : null;
    return {configId, modelName};
}

export function parseAgentId(value: unknown): number | null {
    if (typeof value === "number" && Number.isFinite(value)) {
        return value;
    }
    if (typeof value === "string" && value.trim() !== "" && Number.isFinite(Number(value))) {
        return Number(value);
    }
    return null;
}

export function parseReasoningEffort(value: unknown): string {
    if (typeof value !== "string" || value.trim() === "" || value.trim() === "default") {
        return "default";
    }
    return value.trim().toLowerCase();
}

export function hasOwnSetting(values: Record<string, unknown>, key: string): boolean {
    return Object.prototype.hasOwnProperty.call(values, key)
        && values[key] !== null && values[key] !== undefined;
}

export function scopeLabel(scopeName: string): string {
    switch (scopeName) {
        case "global":
            return "全局";
        case "project":
            return "项目";
        case "session":
            return "会话";
        default:
            return scopeName;
    }
}
