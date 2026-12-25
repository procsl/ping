import type {PartState} from "@assistant-ui/react";

export type ToolLineInfo = {
    prefix: string;
    text: string;
    line: string;
};

export function toolLineOf(toolName: string, argsText: string | undefined): ToolLineInfo {
    const args = safeParseArgs(argsText);
    const name = toolName || "Tool";
    let prefix = name;
    let text = "";

    if (name === "shell") {
        prefix = "Shell";
        text = pickString(args, ["command", "cmd"]);
    } else if (name === "read") {
        prefix = "Read";
        text = pickString(args, ["file_path", "path", "filePath"]);
    } else if (name === "write") {
        prefix = "Write";
        text = pickString(args, ["file_path", "path", "filePath"]);
    } else if (name === "edit") {
        prefix = "Edit";
        text = pickString(args, ["file_path", "path", "filePath"]);
    } else if (name === "glob") {
        prefix = "Glob";
        text = pickString(args, ["pattern", "glob"]);
    } else if (name === "grep") {
        prefix = "Grep";
        text = pickString(args, ["pattern", "regex", "query"]);
    } else {
        text = pickString(args, ["description", "title", "query", "path", "file_path", "pattern"]);
    }

    if (!text) {
        const compact = (argsText ?? "").replace(/\s+/g, " ").trim();
        text = compact && compact !== "{}" ? compact : "";
    }
    const singleLine = text.replace(/\s+/g, " ").trim();
    return {
        prefix,
        text: singleLine,
        line: singleLine ? `${prefix} ${singleLine}` : prefix,
    };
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
        read: "Read",
        write: "Write",
        edit: "Edit",
        glob: "Glob",
        grep: "Grep",
    };
    return labels[toolName] ?? (toolName || "Tool");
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
