import type {PartState} from "@assistant-ui/react";

export type ToolLineInfo = {
    prefix: string;
    text: string;
    line: string;
    args: string[];
    directory?: string;
    fullPath?: string;
};

export function toolLineOf(toolName: string, argsText: string | undefined): ToolLineInfo {
    const args = safeParseArgs(argsText);
    const name = toolName || "Tool";
    let prefix = toolTitleOf(name);
    let text = "";
    let tags: string[] = [];
    let directory: string | undefined;
    let fullPath: string | undefined;

    if (name === "shell") {
        text = pickString(args, ["command", "cmd"]);
    } else if (name === "read" || name === "write" || name === "edit") {
        const filePath = pickString(args, ["path", "file_path", "filePath"]);
        fullPath = filePath || undefined;
        text = filePath ? baseNameOf(filePath) : "";
        directory = filePath ? dirNameOf(filePath) : undefined;
        if (name === "read") {
            const offset = numberValue(args.offset);
            const limit = numberValue(args.limit);
            if (offset !== undefined && offset > 0) tags.push(`offset=${offset}`);
            if (limit !== undefined && limit > 0) tags.push(`limit=${limit}`);
        }
    } else if (name === "glob") {
        directory = pickString(args, ["path"]) || ".";
        text = directory;
        const pattern = pickString(args, ["pattern", "glob"]);
        if (pattern) tags.push(`pattern=${pattern}`);
    } else if (name === "grep") {
        directory = pickString(args, ["path"]) || ".";
        text = directory;
        const pattern = pickString(args, ["pattern", "regex", "query"]);
        const include = pickString(args, ["include", "glob"]);
        if (pattern) tags.push(`pattern=${pattern}`);
        if (include) tags.push(`include=${include}`);
    } else {
        text = pickString(args, ["description", "query", "url", "path", "filePath", "pattern", "name", "title"]);
        tags = genericArgs(args);
    }

    const singleLine = text.replace(/\s+/g, " ").trim();
    const compactArgs = tags.map(item => item.replace(/\s+/g, " ").trim()).filter(Boolean);
    const tail = [singleLine, ...compactArgs].filter(Boolean).join(" ");
    return {
        prefix,
        text: singleLine,
        line: tail ? `${prefix} ${tail}` : prefix,
        args: compactArgs,
        directory,
        fullPath,
    };
}

function baseNameOf(path: string): string {
    const clean = path.replace(/\/+$/, "");
    const idx = clean.lastIndexOf("/");
    return idx >= 0 ? clean.slice(idx + 1) : clean;
}

function dirNameOf(path: string): string {
    const clean = path.replace(/\/+$/, "");
    const idx = clean.lastIndexOf("/");
    if (idx < 0) return ".";
    return idx === 0 ? "/" : clean.slice(0, idx);
}

function numberValue(value: unknown): number | undefined {
    return typeof value === "number" && Number.isFinite(value) ? value : undefined;
}

function genericArgs(args: Record<string, unknown>): string[] {
    const skip = new Set(["description", "query", "url", "filePath", "file_path", "path", "pattern", "name"]);
    const result: string[] = [];
    for (const [key, value] of Object.entries(args)) {
        if (skip.has(key)) continue;
        if (typeof value === "string" || typeof value === "number" || typeof value === "boolean") {
            const text = String(value);
            if (text.length <= 80) result.push(`${key}=${text}`);
        }
        if (result.length >= 3) break;
    }
    return result;
}

export function traceHeaderLabel(toolCount: number, shellOnly: boolean): string {
    if (toolCount === 0) {
        return "处理过程";
    }
    const unit = shellOnly ? "条命令" : "个操作";
    return `已运行 ${toolCount} ${unit}`;
}

export function createTraceGroupBy(content: readonly PartState[]) {
    let lastToolIndex = -1;
    for (let i = 0; i < content.length; i += 1) {
        if (content[i]?.type === "tool-call") {
            lastToolIndex = i;
        }
    }
    let cursor = 0;
    return (part: PartState): readonly `group-${string}`[] => {
        const index = cursor < content.length ? cursor : content.indexOf(part);
        cursor += 1;
        if (part.type === "reasoning" || part.type === "tool-call") {
            return ["group-trace"];
        }
        if (part.type === "text") {
            if (lastToolIndex >= 0 && index !== -1 && index < lastToolIndex) {
                return ["group-trace"];
            }
        }
        return [];
    };
}

export function traceToolStats(
    content: readonly {type: string; toolName?: string}[],
    indices: readonly number[],
): {toolCount: number; shellOnly: boolean} {
    let toolCount = 0;
    let shellCount = 0;
    for (const index of indices) {
        const item = content[index];
        if (item && item.type === "tool-call") {
            toolCount += 1;
            if (item.toolName === "shell") {
                shellCount += 1;
            }
        }
    }
    return {toolCount, shellOnly: toolCount > 0 && shellCount === toolCount};
}

function safeParseArgs(argsText: string | undefined): Record<string, unknown> {
    if (!argsText) {
        return {};
    }
    try {
        const parsed: unknown = JSON.parse(argsText);
        return parsed && typeof parsed === "object" && !Array.isArray(parsed)
            ? parsed as Record<string, unknown>
            : {};
    } catch {
        return {};
    }
}

function pickString(args: Record<string, unknown>, keys: string[]): string {
    for (const key of keys) {
        const value = args[key];
        if (typeof value === "string" && value.trim()) {
            return value;
        }
    }
    return "";
}


export function toolTitleOf(toolName: string): string {
    const labels: Record<string, string> = {
        shell: "Shell",
        bash: "Shell",
        read: "读取",
        write: "写入",
        edit: "编辑",
        glob: "Glob",
        grep: "Grep",
    };
    return labels[toolName] ?? `调用了 ${toolName || "Tool"}`;
}

export function shellDetailText(argsText: string | undefined, resultText: string): {command: string; output: string} {
    const args = safeParseArgs(argsText);
    const command = pickString(args, ["command", "cmd"]) || (argsText ?? "").trim();
    const output = stripAnsi(resultText).replace(/\r\n?/g, "\n").trimEnd();
    return {command, output};
}

export function reasoningDurationSeconds(timing?: {startedAt: number; completedAt?: number}): number | undefined {
    if (!timing || timing.completedAt === undefined || timing.completedAt < timing.startedAt) {
        return undefined;
    }
    return Math.max(1, Math.round((timing.completedAt - timing.startedAt) / 1000));
}

function stripAnsi(text: string): string {
    // eslint-disable-next-line no-control-regex
    return text.replace(/\u001b\[[0-?]*[ -\/]*[@-~]/g, "");
}
