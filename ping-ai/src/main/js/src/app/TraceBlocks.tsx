import {useEffect, useMemo, useRef, useState, type CSSProperties, type ReactNode} from "react";
import {
    INTERNAL,
    useAuiState,
    type ReasoningMessagePartProps,
    type ToolCallMessagePartProps,
} from "@assistant-ui/react";
import MarkdownText from "./MarkdownText";
import {
    AudioIcon,
    ChevronDownIcon,
    FileTextIcon,
    VideoIcon,
} from "./icons";
import {parseToolArgs, resolveToolView, resultTextOf} from "./toolViews/registry";
import {extractToolMedia, type ToolMediaItem} from "./toolViews/mediaResult";
import {useMediaPreview} from "./media/MediaPreviewContext";
import type {PreviewItem} from "./media/mediaTypes";
import {
    reasoningDurationSeconds,
    toolLineOf,
    toolTitleOf,
    traceHeaderLabel,
    traceToolStats,
} from "./traceUtils";

export function AssistantText({text, status}: {text: string; status: {type: string}}) {
    const part = INTERNAL.useSmooth(
        {type: "text", text, status} as Parameters<typeof INTERNAL.useSmooth>[0],
        true,
    );
    return (
        <MarkdownText
            text={part.text}
            status={part.status.type === "running" ? "running" : "complete"}
        />
    );
}

export function TraceGroup({indices, children}: {
    indices: readonly number[];
    status?: {type: string};
    children: ReactNode;
}) {
    const [open, setOpen] = useState(true);
    const content = useAuiState(s => s.message.parts);
    const stats = useMemo(() => traceToolStats(content, indices), [content, indices]);
    const label = traceHeaderLabel(stats.toolCount, stats.shellOnly);

    return (
        <div className="my-1.5">
            <button
                type="button"
                aria-expanded={open}
                onClick={() => setOpen(prev => !prev)}
                className="flex items-center gap-1.5 rounded-[4px] py-0.5 text-left text-[14px] font-medium leading-5 text-[var(--fg)] transition-colors hover:text-[var(--fg-muted)]"
            >
                <span>{label}</span>
                <ChevronDownIcon className={`h-3.5 w-3.5 text-[var(--fg-muted)] transition-transform duration-150 ${open ? "" : "-rotate-90"}`}/>
            </button>
            {open && (
                <div className="mt-2 flex flex-col gap-2">
                    {children}
                </div>
            )}
        </div>
    );
}

export function ReasoningTraceLeaf({text, status, timing}: ReasoningMessagePartProps) {
    const trimmed = text.trim();
    const isLong = trimmed.length > 160 || trimmed.split(/\r?\n/).length > 3;
    const [open, setOpen] = useState(!isLong || status.type === "running");
    const [measuredSec, setMeasuredSec] = useState<number | undefined>(undefined);
    const startRef = useRef<number | null>(null);
    const running = status.type === "running";

    useEffect(() => {
        if (running) {
            if (startRef.current === null) {
                startRef.current = Date.now();
            }
            return;
        }
        if (startRef.current !== null) {
            setMeasuredSec(Math.max(1, Math.round((Date.now() - startRef.current) / 1000)));
            startRef.current = null;
        }
    }, [running]);

    if (!trimmed) {
        return null;
    }
    const durationSec = reasoningDurationSeconds(timing) ?? measuredSec;
    const label = durationSec !== undefined ? `思考 ${durationSec} 秒` : "思考";

    return (
        <div className="min-w-0">
            <button
                type="button"
                aria-expanded={open}
                onClick={() => setOpen(prev => !prev)}
                className="flex items-center gap-1 rounded-[4px] py-0.5 text-left text-[13px] font-medium leading-5 text-[var(--fg-muted)] transition-colors hover:text-[var(--fg)]"
            >
                <span>{label}</span>
                <ChevronDownIcon className={`h-3 w-3 transition-transform duration-150 ${open ? "" : "-rotate-90"}`}/>
            </button>
            {open && (
                <div className="reasoning-md mt-2">
                    <MarkdownText text={text} status={running ? "running" : "complete"}/>
                </div>
            )}
        </div>
    );
}

export function TraceToolLeaf(part: ToolCallMessagePartProps) {
    const hasResult = part.result !== undefined && part.result !== null;
    const isError = part.isError === true;
    const toolName = part.toolName || "Tool";
    const [open, setOpen] = useState(() => isError || toolName === "read");
    const args = useMemo(() => parseToolArgs(part.argsText), [part.argsText]);
    const resultText = useMemo(() => resultTextOf(part.result), [part.result]);
    const mediaResult = useMemo(() => extractToolMedia(resultText), [resultText]);
    const view = useMemo(() => resolveToolView({
        toolName,
        args,
        rawArgs: part.argsText ?? "",
        result: part.result,
        resultText: mediaResult.cleanText,
        isError,
        hasResult,
        running: !hasResult && !isError,
        mode: "chat",
    }), [args, hasResult, isError, mediaResult.cleanText, part.argsText, part.result, toolName]);

    const info = useMemo(() => toolLineOf(toolName, part.argsText), [toolName, part.argsText]);
    const running = !hasResult && !isError;
    const title = toolTitleOf(toolName);
    const summary = info.text;
    const tint = toolTintColor(toolName);

    useEffect(() => {
        if (isError) {
            setOpen(true);
        }
    }, [isError]);

    const headerStyle: CSSProperties = {
        backgroundColor: isError
            ? "color-mix(in oklab, var(--danger) 13%, var(--bg-surface))"
            : `color-mix(in oklab, ${tint} 14%, var(--bg-surface))`,
    };

    return (
        <div className="group/tool min-w-0 overflow-hidden rounded-[8px] bg-[var(--bg-deep)]">
            <button
                type="button"
                aria-expanded={open}
                onClick={() => setOpen(prev => !prev)}
                className="flex min-h-[36px] w-full items-center gap-2 px-3 py-1.5 text-left transition-colors hover:brightness-[0.98]"
                style={headerStyle}
            >
                <span className={`shrink-0 font-sans text-[13px] font-medium leading-5 sm:text-[14px] ${
                    isError ? "text-[var(--danger-fg)]" : "text-[var(--fg)]"
                } ${running ? "animate-pulse" : ""}`}>
                    {title}
                </span>
                {summary && (
                    <span
                        title={info.fullPath ?? summary}
                        className={`min-w-0 flex-1 truncate font-mono text-[12px] leading-5 ${
                            isError ? "text-[var(--danger-fg)]" : "text-[var(--fg-muted)]"
                        }`}
                    >
                        {summary}
                    </span>
                )}
                {!summary && <span className="min-w-0 flex-1"/>}
                {info.args.length > 0 && (
                    <span className="hidden shrink-0 items-center gap-1.5 font-mono text-[11px] leading-4 text-[var(--fg-faint)] md:flex">
                        {info.args.slice(0, 2).map(arg => <span key={arg}>{arg}</span>)}
                    </span>
                )}
                {running && (
                    <span className="shrink-0 text-[11px] leading-4 text-[var(--fg-muted)]">执行中</span>
                )}
                {isError && (
                    <span className="shrink-0 text-[11px] font-medium leading-4 text-[var(--danger-fg)]">失败</span>
                )}
                <ChevronDownIcon className={`h-3 w-3 shrink-0 text-[var(--fg-muted)] transition-transform duration-150 ${
                    open ? "rotate-0" : "-rotate-90"
                }`}/>
            </button>

            {open && (
                <div className="min-w-0 space-y-1.5 px-3 pt-2 pb-2.5">
                    {view.body}
                    {mediaResult.media.length > 0 && (
                        <ToolMediaPreview items={mediaResult.media}/>
                    )}
                </div>
            )}
        </div>
    );
}

function toolTintColor(toolName: string): string {
    if (toolName === "read") return "#0d9488";
    if (toolName === "shell" || toolName === "bash") return "#6366f1";
    if (toolName === "glob") return "#0284c7";
    if (toolName === "grep") return "#9333ea";
    if (toolName === "write" || toolName === "edit") return "#d97706";
    return "#64748b";
}

function ToolMediaPreview({items}: {items: ToolMediaItem[]}) {
    const preview = useMediaPreview();
    const images: PreviewItem[] = items
        .filter(item => item.contentType.startsWith("image/"))
        .map(toPreviewItem);

    return (
        <div className="flex flex-wrap gap-2">
            {items.map(item => {
                const target = toPreviewItem(item);
                if (item.contentType.startsWith("image/")) {
                    return (
                        <button
                            key={item.fileId}
                            type="button"
                            onClick={() => preview.open(target, images)}
                            title={`${item.name} · 点击放大预览`}
                            className="block overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] transition-shadow hover:shadow-sm"
                        >
                            <img src={target.url} alt={item.name} className="max-h-32 max-w-[200px] object-contain"/>
                        </button>
                    );
                }
                return (
                    <button
                        key={item.fileId}
                        type="button"
                        onClick={() => preview.open(target)}
                        className="flex max-w-[280px] items-center gap-2 rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-2.5 py-2 text-left transition-colors hover:bg-[var(--fill-soft)]"
                    >
                        {item.contentType.startsWith("audio/") ? (
                            <AudioIcon className="h-4 w-4 shrink-0 text-[var(--fg-muted)]"/>
                        ) : item.contentType.startsWith("video/") ? (
                            <VideoIcon className="h-4 w-4 shrink-0 text-[var(--fg-muted)]"/>
                        ) : (
                            <FileTextIcon className="h-4 w-4 shrink-0 text-[var(--fg-muted)]"/>
                        )}
                        <span className="min-w-0">
                            <span className="block truncate text-[12px] font-medium text-[var(--fg)]">{item.name}</span>
                            <span className="block text-[10px] text-[var(--fg-muted)]">点击在预览器中打开</span>
                        </span>
                    </button>
                );
            })}
        </div>
    );
}

function toPreviewItem(item: ToolMediaItem): PreviewItem {
    return {
        url: item.url || `/v1/ai/files/${encodeURIComponent(item.fileId)}`,
        name: item.name,
        contentType: item.contentType,
    };
}
