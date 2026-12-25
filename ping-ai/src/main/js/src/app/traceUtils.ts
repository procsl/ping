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

export function traceHeaderLabel(toolCount: number, shellOnly: boolean, running: boolean): string {
    if (toolCount === 0) {
        return running ? "思考中" : "思考过程";
    }
    const unit = shellOnly ? "条命令" : "个操作";
    return `已运行 ${toolCount} ${unit}`;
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
