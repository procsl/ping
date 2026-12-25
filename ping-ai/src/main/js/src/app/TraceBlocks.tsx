import {useEffect, useMemo, useRef, useState, type ReactNode} from "react";
import {
    INTERNAL,
    useAuiState,
    type ReasoningMessagePartProps,
    type ToolCallMessagePartProps,
} from "@assistant-ui/react";
import MarkdownText from "./MarkdownText";
import {
    AudioIcon,
    CheckIcon,
    ChevronDownIcon,
    CopyIcon,
    FileTextIcon,
    VideoIcon,
} from "./icons";
import {copyText} from "./clipboard";
import {parseToolArgs, resolveToolView, resultTextOf} from "./toolViews/registry";
import {extractToolMedia, type ToolMediaItem} from "./toolViews/mediaResult";
import {iconButtonClassName} from "./ui";
import {useMediaPreview} from "./media/MediaPreviewContext";
import type {PreviewItem} from "./media/mediaTypes";
import {
    reasoningDurationSeconds,
    shellDetailText,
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
                <div className="ml-1 mt-2 border-l border-[var(--border)] pl-3.5 sm:pl-4">
                    <div className="flex flex-col gap-3 py-0.5">
                        {children}
                    </div>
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
    const [open, setOpen] = useState(isError);
    const [copied, setCopied] = useState(false);
    const toolName = part.toolName || "Tool";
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
    const running = part.status.type === "running" || (!hasResult && !isError);
    const isShell = toolName === "shell" || toolName === "bash";
    const isRead = toolName === "read";
    const title = toolTitleOf(toolName);
    const shellDetail = useMemo(
        () => isShell ? shellDetailText(part.argsText, hasResult ? resultText : "") : null,
        [hasResult, isShell, part.argsText, resultText],
    );

    const copyShell = (event: React.MouseEvent) => {
        event.stopPropagation();
        if (!shellDetail) {
            return;
        }
        const content = `$ ${shellDetail.command}${shellDetail.output ? `\n\n${shellDetail.output}` : ""}`;
        void copyText(content).then(ok => {
            if (ok) {
                setCopied(true);
                window.setTimeout(() => setCopied(false), 1500);
            }
        });
    };

    const arrow = (
        <span className="flex h-6 w-6 shrink-0 items-center justify-center">
            <ChevronDownIcon className={`h-4 w-4 text-[var(--fg-faint)] transition-all duration-150 ${
                open ? "rotate-0 opacity-100" : "-rotate-90 opacity-0 group-hover/tool:opacity-100"
            }`}/>
        </span>
    );

    if (isRead) {
        const readRowInner = (
            <span className="flex min-w-0 items-baseline gap-2 overflow-hidden" title={info.fullPath}>
                <span className={`shrink-0 font-sans text-[14px] font-medium leading-5 ${
                    isError ? "text-[var(--danger-fg)]" : "text-[var(--fg)]"
                } ${running ? "animate-pulse" : ""}`}>
                    {title}
                </span>
                {!running && !isError && info.text && (
                    <span className="shrink-0 max-w-[45%] truncate text-[14px] leading-5 text-[var(--fg-muted)]">
                        {info.text}
                    </span>
                )}
                {!running && !isError && info.args.map(arg => (
                    <span key={arg} className="shrink-0 text-[14px] leading-5 text-[var(--fg-muted)]">{arg}</span>
                ))}
            </span>
        );
        return (
            <div className="group/tool min-w-0">
                {isError ? (
                    <>
                        <button
                            type="button"
                            aria-expanded={open}
                            onClick={() => setOpen(prev => !prev)}
                            className="flex h-8 w-full items-center justify-between gap-2 rounded-[4px] text-left"
                        >
                            {readRowInner}
                            {arrow}
                        </button>
                        {open && (
                            <pre className="m-0 mt-1 max-h-[240px] overflow-y-auto whitespace-pre-wrap break-words font-mono text-[12px] leading-5 text-[var(--danger-fg)]">
                                {mediaResult.cleanText || resultText}
                            </pre>
                        )}
                    </>
                ) : (
                    <div className="flex h-8 w-full min-w-0 items-center justify-start rounded-[4px]">
                        {readRowInner}
                    </div>
                )}
                {mediaResult.media.length > 0 && (
                    <ToolMediaPreview items={mediaResult.media}/>
                )}
            </div>
        );
    }

    if (isShell) {
        const bodyText = shellDetail
            ? `$ ${shellDetail.command}${shellDetail.output ? `\n\n${shellDetail.output}` : ""}`
            : "";
        return (
            <div className="group/tool min-w-0">
                <button
                    type="button"
                    aria-expanded={open}
                    disabled={running}
                    onClick={() => {
                        if (!running) {
                            setOpen(prev => !prev);
                        }
                    }}
                    className={`flex h-8 w-full items-center justify-between gap-2 rounded-[4px] text-left transition-colors ${
                        running ? "cursor-default" : "cursor-pointer"
                    }`}
                >
                    <span className="flex min-w-0 items-baseline gap-2">
                        <span className={`shrink-0 font-sans text-[14px] font-medium leading-5 ${
                            isError ? "text-[var(--danger-fg)]" : "text-[var(--fg)]"
                        } ${running ? "animate-pulse" : ""}`}>
                            {title}
                        </span>
                        {!open && !running && info.text && (
                            <span className={`min-w-0 truncate font-sans text-[13px] leading-5 ${
                                isError ? "text-[var(--danger-fg)]" : "text-[var(--fg-muted)]"
                            }`}>
                                {info.text}
                            </span>
                        )}
                    </span>
                    {!running && arrow}
                </button>
                {open && (
                    <div className="group/bash relative mt-1 overflow-hidden rounded-[6px] border border-[var(--border)] bg-transparent">
                        <div className="absolute right-1 top-1 z-10 opacity-0 transition-opacity focus-within:opacity-100 group-hover/bash:opacity-100">
                            <button
                                type="button"
                                aria-label={copied ? "已复制" : "复制命令与输出"}
                                onClick={copyShell}
                                className={`${iconButtonClassName("sm")} bg-[var(--bg-surface)]`}
                            >
                                {copied ? <CheckIcon className="h-3.5 w-3.5"/> : <CopyIcon className="h-3.5 w-3.5"/>}
                            </button>
                        </div>
                        <div className="no-scrollbar max-h-[240px] overflow-y-auto">
                            <pre className="m-0 p-3 font-mono text-[13px] leading-[22px] whitespace-pre-wrap break-words text-[var(--fg)]">
                                <code>{bodyText}</code>
                            </pre>
                        </div>
                    </div>
                )}
            </div>
        );
    }

    const plainOutput = toolName === "glob" || toolName === "grep";
    const bodyContent = open ? (
        isError ? (
            <pre className="m-0 max-h-[240px] overflow-y-auto whitespace-pre-wrap break-words font-mono text-[12px] leading-5 text-[var(--danger-fg)]">
                {mediaResult.cleanText || resultText}
            </pre>
        ) : plainOutput ? (
            hasResult ? (
                <div className="no-scrollbar max-h-[240px] overflow-y-auto py-0.5">
                    <pre className="m-0 whitespace-pre-wrap break-words font-mono text-[12px] leading-5 text-[var(--fg)]">
                        {mediaResult.cleanText}
                    </pre>
                </div>
            ) : null
        ) : view.body ? (
            <div className="mt-0.5 min-w-0">{view.body}</div>
        ) : null
    ) : null;

    const hasBody = isError || (plainOutput ? hasResult && Boolean(mediaResult.cleanText) : Boolean(view.body));

    return (
        <div className="group/tool min-w-0">
            <button
                type="button"
                aria-expanded={hasBody ? open : false}
                disabled={running || !hasBody}
                onClick={() => {
                    if (!running && hasBody) {
                        setOpen(prev => !prev);
                    }
                }}
                className={`flex h-8 w-full items-center justify-between gap-2 rounded-[4px] text-left transition-colors ${
                    running || !hasBody ? "cursor-default" : "cursor-pointer"
                }`}
            >
                <span className="flex min-w-0 flex-1 items-baseline gap-2 overflow-hidden" title={info.fullPath}>
                    <span className={`shrink-0 font-sans text-[14px] font-medium leading-5 ${
                        isError ? "text-[var(--danger-fg)]" : "text-[var(--fg)]"
                    } ${running ? "animate-pulse" : ""}`}>
                        {title}
                    </span>
                    {!running && info.text && (
                        <span className={`shrink-0 max-w-[45%] truncate font-sans text-[14px] leading-5 ${
                            isError ? "text-[var(--danger-fg)]" : "text-[var(--fg-muted)]"
                        }`}>
                            {info.text}
                        </span>
                    )}
                    {!running && !plainOutput && info.directory && info.text && (
                        <span className="hidden min-w-0 truncate font-sans text-[12px] leading-5 text-[var(--fg-faint)] sm:inline">
                            {info.directory}
                        </span>
                    )}
                    {!running && info.args.map(arg => (
                        <span key={arg} className="min-w-0 truncate font-sans text-[14px] leading-5 text-[var(--fg-muted)]">
                            {arg}
                        </span>
                    ))}
                </span>
                {!running && hasBody && arrow}
            </button>
            {open && bodyContent}
            {open && mediaResult.media.length > 0 && <ToolMediaPreview items={mediaResult.media}/>}
        </div>
    );
}

function ToolMediaPreview({items}: {items: ToolMediaItem[]}) {
    const preview = useMediaPreview();
    const images: PreviewItem[] = items
        .filter(item => item.contentType.startsWith("image/"))
        .map(toPreviewItem);

    return (
        <div className="mt-1.5 flex flex-wrap gap-2">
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
