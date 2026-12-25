import {useEffect, useMemo, useRef, useState, type ReactNode} from "react";
import {
    INTERNAL,
    useAuiState,
    type ReasoningMessagePartProps,
    type ToolCallMessagePartProps,
} from "@assistant-ui/react";
import MarkdownText from "./MarkdownText";
import {CheckIcon, ChevronDownIcon, CopyIcon} from "./icons";
import {copyText} from "./clipboard";
import {parseToolArgs, resolveToolView, resultTextOf} from "./toolViews/registry";
import {iconButtonClassName} from "./ui";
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
    const view = useMemo(() => resolveToolView({
        toolName,
        args,
        rawArgs: part.argsText ?? "",
        result: part.result,
        resultText,
        isError,
        hasResult,
        running: !hasResult && !isError,
        mode: "chat",
    }), [args, hasResult, isError, part.argsText, part.result, resultText, toolName]);

    const info = useMemo(() => toolLineOf(toolName, part.argsText), [toolName, part.argsText]);
    const running = part.status.type === "running" || !hasResult;
    const isShell = toolName === "shell";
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
        const content = shellDetail.output ? `${shellDetail.command}\n\n${shellDetail.output}` : shellDetail.command;
        void copyText(content).then(ok => {
            if (ok) {
                setCopied(true);
                window.setTimeout(() => setCopied(false), 1500);
            }
        });
    };

    return (
        <div className="min-w-0">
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
                    running ? "cursor-default" : "cursor-pointer hover:bg-[var(--fill-soft)]"
                }`}
            >
                <span className="flex min-w-0 items-baseline gap-2">
                    <span className={`shrink-0 font-sans text-[14px] font-medium leading-5 ${isError ? "text-[var(--danger-fg)]" : "text-[var(--fg)]"} ${running ? "animate-pulse" : ""}`}>
                        {title}
                    </span>
                    {!open && !running && info.text && (
                        <span className={`min-w-0 truncate font-sans text-[13px] leading-5 ${isError ? "text-[var(--danger-fg)]" : "text-[var(--fg-muted)]"}`}>
                            {info.text}
                        </span>
                    )}
                </span>
                {!running && (
                    <span className="flex h-6 w-6 shrink-0 items-center justify-center">
                        <ChevronDownIcon className={`h-3.5 w-3.5 text-[var(--fg-faint)] transition-transform duration-150 ${open ? "" : "-rotate-90"}`}/>
                    </span>
                )}
            </button>
            {open && shellDetail && (
                <div className="group relative mt-1 overflow-hidden rounded-[6px] border border-[var(--border)] bg-transparent">
                    <div className="absolute right-1 top-1 z-10 opacity-0 transition-opacity focus-within:opacity-100 group-hover:opacity-100">
                        <button
                            type="button"
                            aria-label={copied ? "已复制" : "复制命令与输出"}
                            onClick={copyShell}
                            className={`${iconButtonClassName("sm")} bg-[var(--bg-surface)]`}
                        >
                            {copied ? <CheckIcon className="h-3.5 w-3.5"/> : <CopyIcon className="h-3.5 w-3.5"/>}
                        </button>
                    </div>
                    {shellDetail.command && (
                        <pre className="m-0 px-3 py-3 font-mono text-[13px] leading-[22px] whitespace-pre-wrap break-words text-[var(--fg)]">
                            <code>{shellDetail.command}</code>
                        </pre>
                    )}
                    {shellDetail.output && (
                        <pre className="scrollbar-thin m-0 max-h-36 overflow-y-auto border-t border-[var(--border)] bg-[var(--bg-deep)] px-3 py-2 font-mono text-[12px] leading-[18px] whitespace-pre-wrap break-words text-[var(--fg-muted)]">
                            <code>{shellDetail.output}</code>
                        </pre>
                    )}
                </div>
            )}
            {open && !isShell && view.body && (
                <div className="mt-1 overflow-hidden rounded-[6px] border border-[var(--border)] bg-transparent px-3 py-2.5">
                    {view.body}
                </div>
            )}
        </div>
    );
}
