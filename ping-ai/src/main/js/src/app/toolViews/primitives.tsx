import { useEffect, useRef, useState, type ReactNode } from "react";
import ResizableBox from "../ResizableBox";
import { copyText } from "../clipboard";
import { CheckIcon, CopyIcon } from "../icons";
import { iconButtonClassName } from "../ui";

export function CopyButton({text, className = ""}: {text: string; className?: string}) {
    const [copied, setCopied] = useState(false);
    const timerRef = useRef<number | null>(null);

    useEffect(() => () => {
        if (timerRef.current !== null) {
            window.clearTimeout(timerRef.current);
        }
    }, []);

    const copy = async () => {
        const done = await copyText(text);
        if (!done) {
            setCopied(false);
            return;
        }
        setCopied(true);
        if (timerRef.current !== null) {
            window.clearTimeout(timerRef.current);
        }
        timerRef.current = window.setTimeout(() => setCopied(false), 1600);
    };

    return (
        <button
            type="button"
            onClick={() => void copy()}
            aria-label={copied ? "已复制" : "复制"}
            title={copied ? "已复制" : "复制"}
            className={`${iconButtonClassName("sm")} ${className}`}
        >
            {copied ? <CheckIcon className="h-3.5 w-3.5"/> : <CopyIcon className="h-3.5 w-3.5"/>}
        </button>
    );
}

export function SectionLabel({children}: {children: ReactNode}) {
    return (
        <div className="mb-1.5 text-[10px] font-medium uppercase tracking-[0.08em] text-[var(--fg-muted)] sm:mb-1">
            {children}
        </div>
    );
}

export function CodeBlock({children, error = false, frame = true, className = ""}: {
    children: ReactNode;
    error?: boolean;
    frame?: boolean;
    className?: string;
}) {
    const boxClass = frame
        ? `rounded-[8px] border sm:rounded-[6px] ${
            error
                ? "border-[var(--danger-border)] bg-[var(--danger-bg)]"
                : "border-[var(--border)] bg-[var(--bg-deep)]"
        }`
        : "";
    return (
        <ResizableBox
            minHeight={32}
            className={`${boxClass} ${className}`}
        >
            <pre className={`m-0 whitespace-pre-wrap break-words font-mono text-[12px] leading-[20px] ${
                frame ? "px-3 py-2.5 sm:px-2.5 sm:py-2 sm:text-[11px] sm:leading-5" : "px-0 py-0.5"
            } ${
                error ? "text-[var(--danger-fg)]" : frame ? "text-[var(--fg-muted)]" : "text-[var(--fg)]"
            }`}>
                {children}
            </pre>
        </ResizableBox>
    );
}

export function ErrorBlock({text, frame = true}: {text: string; frame?: boolean}) {
    return (
        <CodeBlock error frame={frame}>
            {text || "执行失败"}
        </CodeBlock>
    );
}

export function PendingHint({text}: {text: string}) {
    return (
        <div className="flex items-center gap-2 text-[11px] leading-5 text-[var(--fg-muted)]">
            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--fg-muted)]"/>
            {text}
        </div>
    );
}

export function MetaChip({children, mono = false}: {children: ReactNode; mono?: boolean}) {
    return (
        <span className={`inline-flex max-w-full items-center rounded-[4px] bg-[var(--fill-soft)] px-1.5 py-0.5 text-[10px] leading-4 text-[var(--fg-muted)] ${
            mono ? "font-mono" : ""
        }`}>
            <span className="truncate">{children}</span>
        </span>
    );
}

export function EmptyState({text}: {text: string}) {
    return (
        <div className="py-1 text-[12px] leading-5 text-[var(--fg-muted)]">
            {text}
        </div>
    );
}
