import { FileTextIcon, FolderSearchIcon } from "../icons";
import { EmptyState, ErrorBlock, MetaChip, PendingHint } from "./primitives";
import VirtualList from "./VirtualList";
import type { ToolView, ToolViewContext } from "./types";
import { stringArg } from "./utils";

const TRUNCATED_PREFIX = "(Results are truncated";

export function createGlobToolView(context: ToolViewContext): ToolView {
    const pattern = stringArg(context.args, "pattern");
    const path = stringArg(context.args, "path");
    const icon = <FolderSearchIcon className="h-3.5 w-3.5 sm:h-3 sm:w-3"/>;
    const title = `搜索文件 ${pattern || ""}`.trim();
    const subtitle = path ? `范围 ${path}` : "工作区";
    if (context.mode === "approval") {
        return {icon, title, subtitle, subtitleMono: Boolean(path), body: null};
    }
    if (context.isError) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: Boolean(path),
            body: <ErrorBlock text={context.resultText}/>,
        };
    }
    if (!context.hasResult) {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: Boolean(path),
            body: <PendingHint text="正在搜索文件..."/>,
        };
    }
    const text = context.resultText.trim();
    if (text === "No files found") {
        return {
            icon,
            title,
            subtitle,
            subtitleMono: Boolean(path),
            body: <EmptyState text="没有匹配的文件"/>,
        };
    }
    const lines = text.split("\n");
    const truncated = lines.some(line => line.startsWith(TRUNCATED_PREFIX));
    const files = lines.filter(line =>
        line.trim() !== "" && !line.startsWith(TRUNCATED_PREFIX));
    return {
        icon,
        title,
        subtitle,
        subtitleMono: Boolean(path),
        body: (
            <div className="space-y-2">
                <div className="flex flex-wrap items-center gap-1.5">
                    <MetaChip>{files.length} 个文件</MetaChip>
                    {truncated && <MetaChip>结果已截断</MetaChip>}
                </div>
                {files.length === 0 ? (
                    <EmptyState text="没有匹配的文件"/>
                ) : (
                    <VirtualList
                        items={files}
                        estimateSize={28}
                        renderItem={file => (
                            <div className="flex items-start gap-2 px-2.5 py-1.5 font-mono text-[11px] leading-5 text-[var(--fg-muted)]">
                                <FileTextIcon className="mt-0.5 h-3 w-3 shrink-0 text-[var(--fg-faint)]"/>
                                <span className="min-w-0 break-all">{file}</span>
                            </div>
                        )}
                    />
                )}
                {truncated && (
                    <div className="text-[10px] leading-4 text-[var(--warning-fg)]">
                        结果超过 100 条，建议使用更精确的路径或模式
                    </div>
                )}
            </div>
        ),
    };
}
