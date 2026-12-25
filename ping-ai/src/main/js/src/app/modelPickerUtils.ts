import type { ModelConfigView, ProviderCatalogGroup, ProviderModelView } from "../sdk";

export const EFFORT_SCALE = [
    "minimal",
    "low",
    "medium",
    "high",
    "xhigh",
    "max",
] as const;

export const EFFORT_BUTTON_LABELS: Record<string, string> = {
    default: "默认",
    none: "None",
    minimal: "Min",
    low: "Low",
    medium: "Medium",
    high: "High",
    xhigh: "XHigh",
    max: "Max",
};

export const EFFORT_FULL_LABELS: Record<string, string> = {
    default: "模型默认",
    none: "关闭思考 (none)",
    minimal: "Minimal",
    low: "Low",
    medium: "Medium",
    high: "High",
    xhigh: "XHigh",
    max: "Max",
};

export const EFFORT_SHORT_CN: Record<string, string> = {
    default: "默认",
    none: "关闭",
    minimal: "极简",
    low: "低",
    medium: "中",
    high: "高",
    xhigh: "极高",
    max: "最高",
};

export function modelEffortLevels(
    model: ProviderModelView | null | undefined,
): string[] {
    const raw = model?.reasoningEfforts;
    if (!raw || raw.length === 0) {
        return ["low", "medium", "high"];
    }
    const unique = Array.from(new Set(raw.map((item) => item.toLowerCase())));
    const withNone = unique.includes("none");
    const named = unique.filter((item) => item !== "none");
    const orderedKnown = EFFORT_SCALE.filter((level) => named.includes(level));
    const extra = named.filter(
        (item) => !(EFFORT_SCALE as readonly string[]).includes(item),
    );
    const ordered = [...orderedKnown, ...extra];
    return withNone ? ["none", ...ordered] : ordered;
}

export function effortShortCn(effort: string): string {
    return EFFORT_SHORT_CN[effort] ?? effort;
}

export function shortModelLabel(modelId: string): string {
    if (!modelId) {
        return "默认模型";
    }
    const parts = modelId.split("/").filter(Boolean);
    return parts.length > 0 ? parts[parts.length - 1] : modelId;
}

export function formatContextWindow(value: number): string {
    return value.toLocaleString("en-US");
}

export type CapabilityFlag = {
    key: string;
    label: string;
    supported: boolean;
};

export function modelCapabilityFlags(
    model: ProviderModelView,
): CapabilityFlag[] {
    const flags: CapabilityFlag[] = [];
    if (model.inputModalities != null) {
        const inputs = model.inputModalities;
        flags.push(
            {
                key: "image",
                label: "图像",
                supported: inputs.includes("image"),
            },
            { key: "pdf", label: "PDF", supported: inputs.includes("pdf") },
            {
                key: "audio",
                label: "音频",
                supported: inputs.includes("audio"),
            },
            {
                key: "video",
                label: "视频",
                supported: inputs.includes("video"),
            },
        );
    }
    if (model.reasoning != null) {
        flags.push({
            key: "reasoning",
            label: "推理",
            supported: model.reasoning,
        });
    }
    if (model.toolCall != null) {
        flags.push({ key: "tool", label: "工具", supported: model.toolCall });
    }
    return flags;
}

export function splitModelLabel(name: string): {main: string; suffix: string | null} {
    const idx = name.lastIndexOf(" · ");
    if (idx <= 0) {
        return {main: name, suffix: null};
    }
    return {main: name.slice(0, idx), suffix: name.slice(idx + 3)};
}

export function resolveModelDisplayLabel(opts: {
    modelId: number | null;
    modelName?: string | null;
    defaultModelId?: number | null;
    models: ModelConfigView[];
    groups?: ProviderCatalogGroup[] | null;
}): string {
    const groups = opts.groups ?? [];
    if (opts.modelId !== null) {
        const cfg = opts.models.find(item => item.id === opts.modelId);
        const group = groups.find(item => item.configId === opts.modelId);
        const target = opts.modelName ?? group?.defaultModel ?? cfg?.model ?? "";
        const found = group?.models.find(item => item.id === target);
        return found?.name || shortModelLabel(target) || cfg?.name || "默认模型";
    }
    const cfg = opts.models.find(item => item.id === opts.defaultModelId);
    if (!cfg) {
        return "默认模型";
    }
    const group = groups.find(item => item.configId === cfg.id);
    const found = group?.models.find(item => item.id === cfg.model);
    return found?.name || cfg.model || cfg.name;
}
