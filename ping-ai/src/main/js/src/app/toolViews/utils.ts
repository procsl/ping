import type { ToolArgs } from "./types";

export function parseToolArgs(raw: string | undefined): ToolArgs {
    if (!raw) {
        return {};
    }
    try {
        const value = JSON.parse(raw) as unknown;
        if (value && typeof value === "object" && !Array.isArray(value)) {
            return value as ToolArgs;
        }
    } catch {
        return {};
    }
    return {};
}

export function stringArg(args: ToolArgs, key: string, fallback = ""): string {
    const value = args[key];
    if (typeof value === "string") {
        return value;
    }
    if (typeof value === "number") {
        return String(value);
    }
    return fallback;
}

export function numberArg(args: ToolArgs, key: string): number | undefined {
    const value = args[key];
    if (typeof value === "number" && Number.isFinite(value)) {
        return value;
    }
    if (typeof value === "string" && value.trim() !== "") {
        const parsed = Number(value);
        return Number.isFinite(parsed) ? parsed : undefined;
    }
    return undefined;
}

export function resultTextOf(value: unknown): string {
    if (typeof value === "string") {
        return normalizeToolResultString(value);
    }
    if (value === undefined || value === null) {
        return "";
    }
    try {
        return JSON.stringify(value, null, 2);
    } catch {
        return String(value);
    }
}

export function normalizeToolResultString(text: string): string {
    const trimmed = text.trim();
    if (trimmed.length >= 2 && trimmed.startsWith("\"") && trimmed.endsWith("\"")) {
        try {
            const parsed = JSON.parse(trimmed) as unknown;
            if (typeof parsed === "string") {
                return parsed;
            }
        } catch {
            return text;
        }
    }
    return text;
}

export function prettyJson(text: string): string {
    try {
        return JSON.stringify(JSON.parse(text), null, 2);
    } catch {
        return text;
    }
}

export function parseJsonValue(text: string): unknown {
    const trimmed = text.trim();
    if (!trimmed || (trimmed[0] !== "{" && trimmed[0] !== "[")) {
        return undefined;
    }
    try {
        const value = JSON.parse(trimmed) as unknown;
        return value && typeof value === "object" ? value : undefined;
    } catch {
        return undefined;
    }
}

export function formatDuration(ms: number): string {
    if (ms >= 60_000) {
        const seconds = Math.round(ms / 1000);
        return `${seconds} 秒`;
    }
    if (ms >= 1000) {
        return `${(ms / 1000).toFixed(ms % 1000 === 0 ? 0 : 1)} 秒`;
    }
    return `${ms} 毫秒`;
}
