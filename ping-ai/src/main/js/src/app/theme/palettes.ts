export const MODE_STORAGE_KEY = "ping-ai-theme-mode";
export const PALETTE_STORAGE_KEY = "ping-ai-theme-palette";
export const DEFAULT_PALETTE = "default";

export type PalettePreset = {
    id: string;
    label: string;
    swatches: [string, string, string];
};

/** 配色值取自开源预设 tweakcn（jnsahaj/tweakcn）与 shadcn/ui neutral 预设。 */
export const PALETTES = [
    {id: "default", label: "经典纸感", swatches: ["#fafafa", "#171717", "#2f6f68"]},
    {id: "catppuccin", label: "Catppuccin", swatches: ["#eff1f5", "#8839ef", "#04a5e5"]},
    {id: "ocean-breeze", label: "海洋清风", swatches: ["#f0f8ff", "#22c55e", "#38bdf8"]},
    {id: "t3-chat", label: "玫瑰暮紫", swatches: ["#faf5fa", "#a84370", "#db2777"]},
    {id: "amber-minimal", label: "琥珀暖调", swatches: ["#ffffff", "#f59e0b", "#b45309"]},
] as const satisfies readonly PalettePreset[];

export type PaletteId = (typeof PALETTES)[number]["id"];

export function isPaletteId(value: unknown): value is PaletteId {
    return typeof value === "string" && PALETTES.some(item => item.id === value);
}

export function readStoredPalette(): PaletteId {
    try {
        const stored = localStorage.getItem(PALETTE_STORAGE_KEY);
        return isPaletteId(stored) ? stored : DEFAULT_PALETTE;
    } catch {
        return DEFAULT_PALETTE;
    }
}
