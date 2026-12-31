import { FileTextIcon, SearchIcon } from "../icons";
import { EmptyState, ErrorBlock, PendingHint } from "./primitives";
import VirtualList from "./VirtualList";
import type { ToolView, ToolViewContext } from "./types";
import { stringArg } from "./utils";

const TRUNCATED_PREFIX = "(Results are truncated";

type GrepGroup = {
    file: string;
    matches: Array<{line: string; text: string}>;
};

type GrepRow =
    | {kind: "file"; file: string}
    | {kind: "match"; file: string; line: string; text: string};

export function createGrepToolView(context: ToolViewContext): ToolView {
    const framed = context.mode !== "chat";
    const pattern = stringArg(context.args, "pattern");
    const path = stringArg(context.args, "path");
    const include = stringArg(context.args, "include");
    const icon = <SearchIcon className="h-3.5 w-3.5 sm:h-3 sm:w-3"/>;
    const title = `搜索内容 ${pattern || ""}`.trim();
    const subtitleParts: string[] = [];
    if (path) {
        subtitleParts.push(`范围 ${path}`);
    }
    if (include) {
        subtitleParts.push(`include ${include}`);
    }
    const subtitle = subtitleParts.length > 0 ? subtitleParts.join(" · ") : "工作区";
    if (context.mode === "approval") {
        return {icon, title, subtitle, subtitleMono: true, body: null};
    }
    if (context.isError) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: true,
            body: <ErrorBlock frame={framed} text={context.resultText}/>,
        };
    }
    if (!context.hasResult) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: true,
            body: <PendingHint text="正在搜索内容..."/>,
        };
    }
    const text = context.resultText.trim();
    if (text === "No files found") {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: true,
            body: <EmptyState text="没有匹配内容"/>,
        };
    }
    const parsed = parseGrep(text);
    if (parsed.groups.length === 0) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: true,
            body: <EmptyState text={text || "没有匹配内容"}/>,
        };
    }
    const rows: GrepRow[] = parsed.groups.flatMap(group => [
        {kind: "file", file: group.file},
        ...group.matches.map(match => ({
            kind: "match" as const,
            file: group.file,
            line: match.line,
            text: match.text,
        })),
    ]);
    return {
        icon,
        title,
        subtitle,
        subtitleMono: true,
        body: (
            <div className="space-y-1.5">
                <div className="flex flex-wrap items-center gap-2 px-0 text-[11px] leading-4 text-[var(--fg-muted)]">
                    {parsed.summary && <span>{parsed.summary}</span>}
                    {parsed.truncated && (
                        <span className="text-[var(--warning-fg)]">结果已截断，建议使用更精确的模式</span>
                    )}
                </div>
                <VirtualList
                    items={rows}
                    estimateSize={28}
                    frame={framed}
                    getKey={(row, index) => row.kind === "file"
                        ? `file-${row.file}`
                        : `match-${row.file}-${row.line}-${index}`}
                    renderItem={row => row.kind === "file" ? (
                        <div className="mt-1 flex items-start gap-2 px-0 pt-1 font-mono text-[12px] font-medium leading-5 text-[var(--fg)]">
                            <FileTextIcon className="mt-1 h-3 w-3 shrink-0 text-[var(--fg-faint)]"/>
                            <span className="min-w-0 break-all">{row.file}</span>
                        </div>
                    ) : (
                        <div className="flex items-start gap-2 py-0.5 pl-5 pr-0">
                            <span className="w-9 shrink-0 font-mono text-[11px] leading-5 text-[var(--fg-faint)]">
                                {row.line}
                            </span>
                            <span className="min-w-0 flex-1 whitespace-pre-wrap break-words font-mono text-[12px] leading-5 text-[var(--fg-muted)]">
                                {row.text}
                            </span>
                        </div>
                    )}
                />
            </div>
        ),
    };
}

function parseGrep(text: string): {summary: string; truncated: boolean; groups: GrepGroup[]} {
    const lines = text.split("\n");
    const groups: GrepGroup[] = [];
    let summary = "";
    let truncated = false;
    for (const line of lines) {
        if (line === "") {
            continue;
        }
        if (line.startsWith("Found ")) {
            summary = line;
            continue;
        }
        if (line.startsWith(TRUNCATED_PREFIX)) {
            truncated = true;
            continue;
        }
        if (!line.startsWith("  Line ")) {
            const file = line.endsWith(":") ? line.slice(0, -1) : line;
            groups.push({file, matches: []});
            continue;
        }
        const match = /^ {2}Line (\d+): ?(.*)$/.exec(line);
        if (match && groups.length > 0) {
            groups[groups.length - 1].matches.push({line: match[1], text: match[2]});
        }
    }
    return {summary, truncated, groups};
}
