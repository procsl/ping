import {useMemo, useState, type ReactNode} from "react";
import {
    groupPartByType,
    INTERNAL,
    useAuiState,
    type ReasoningMessagePartProps,
    type ToolCallMessagePartProps,
} from "@assistant-ui/react";
import MarkdownText from "./MarkdownText";
import {ChevronDownIcon} from "./icons";
import {parseToolArgs, resolveToolView, resultTextOf} from "./toolViews/registry";
import {toolLineOf, traceHeaderLabel, traceToolStats} from "./traceUtils";

export const traceGroupBy = groupPartByType({
    reasoning: ["group-trace"],
    "tool-call": ["group-trace"],
});

export function TraceGroup({indices, status, children}: {
    indices: readonly number[];
    status: {type: string};
    children: ReactNode;
}) {
    const [open, setOpen] = useState(true);
    const content = useAuiState(s => s.message.content);
    const stats = useMemo(() => traceToolStats(content, indices), [content, indices]);
    const running = status.type === "running";
    const label = traceHeaderLabel(stats.toolCount, stats.shellOnly, running);

    return (
        <div className="my-1.5">
            <button
                type="button"
                aria-expanded={open}
                onClick={() => setOpen(prev => !prev)}
                className="flex items-center gap-1.5 rounded-[4px] py-0.5 text-left text-[13px] font-medium leading-5 text-[var(--fg)] transition-colors hover:text-[var(--fg-muted)]"
            >
                <span>{label}</span>
                {running && <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--fg-muted)]"/>}
                <ChevronDownIcon className={`h-3 w-3 text-[var(--fg-muted)] transition-transform duration-150 ${open ? "" : "-rotate-90"}`}/>
            </button>
            {open && (
                <div className="ml-1 mt-2 border-l border-[var(--border)] pl-3.5 sm:pl-4">
                    <div className="flex flex-col gap-3.5 py-0.5">
                        {children}
                    </div>
                </div>
            )}
        </div>
    );
}

export function ReasoningTraceLeaf({text, status}: ReasoningMessagePartProps) {
    if (!text.trim()) {
        return null;
    }
    return (
        <div className="min-w-0">
            <div className="text-[12px] leading-4 text-[var(--fg-muted)]">
                {status.type === "running" ? "思考中" : "思考"}
            </div>
            <div className="mt-1 text-[14px] leading-[23px] text-[var(--fg)]">
                <MarkdownText text={text} status={status.type === "running" ? "running" : "complete"}/>
            </div>
        </div>
    );
}

export function TraceToolLeaf(part: ToolCallMessagePartProps) {
    const hasResult = part.result !== undefined && part.result !== null;
    const isError = part.isError === true;
    const [open, setOpen] = useState(isError);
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

    return (
        <div className="min-w-0">
            <button
                type="button"
                aria-expanded={open}
                onClick={() => setOpen(prev => !prev)}
                title={info.line}
                className={`flex w-full items-center gap-2 rounded-[4px] py-0.5 text-left font-mono text-[12px] leading-5 transition-colors ${
                    isError
                        ? "text-[var(--danger-fg)]"
                        : "text-[var(--fg)] hover:bg-[var(--fill-soft)]"
                }`}
            >
                <span className="truncate">{info.line}</span>
                {running && (
                    <span className="h-1.5 w-1.5 shrink-0 animate-pulse rounded-full bg-[var(--fg-muted)]"/>
                )}
            </button>
            {open && view.body && (
                <div className="mt-1.5 overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-2.5 py-2.5 sm:px-3">
                    {view.body}
                </div>
            )}
        </div>
    );
}

