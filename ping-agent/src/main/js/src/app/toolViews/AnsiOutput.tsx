import { useMemo, type CSSProperties } from "react";
import Anser from "anser";
import ResizableBox from "../ResizableBox";
import { CopyButton } from "./primitives";

type Props = {
    text: string;
    error?: boolean;
    copyable?: boolean;
    frame?: boolean;
    className?: string;
};

export default function AnsiOutput({
    text,
    error = false,
    copyable = true,
    frame = true,
    className = "",
}: Props) {
    const normalized = useMemo(() => text.replace(/\r\n?/g, "\n"), [text]);
    const tokens = useMemo(() => {
        try {
            return Anser.ansiToJson(normalized, {remove_empty: true});
        } catch {
            return null;
        }
    }, [normalized]);
    const boxClass = frame
        ? error
            ? "rounded-[8px] border border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)] sm:rounded-[6px]"
            : "rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)] sm:rounded-[6px]"
        : error
            ? "text-[var(--danger-fg)]"
            : "text-[var(--fg-muted)]";
    return (
        <div className="relative">
            {copyable && (
                <CopyButton
                    text={normalized}
                    className="absolute right-1.5 top-1.5 z-20 border border-[var(--border)] bg-[var(--bg-surface)]/90 backdrop-blur-sm"
                />
            )}
            <ResizableBox
                minHeight={40}
                className={`${boxClass} ${className}`}
            >
                <pre className={`m-0 whitespace-pre-wrap break-words font-mono text-[12px] leading-[20px] ${
                    frame ? "px-3 py-2.5 sm:px-2.5 sm:py-2 sm:text-[11px] sm:leading-5" : "px-0 py-0.5 text-[12px]"
                } ${
                    copyable ? "pr-10" : ""
                }`}>
                    <code>
                        {tokens
                            ? tokens.map((token, index) => (
                                <span key={index} style={tokenStyle(token)}>{token.content}</span>
                            ))
                            : normalized}
                    </code>
                </pre>
            </ResizableBox>
        </div>
    );
}

function tokenStyle(token: {
    fg: string | null;
    bg: string | null;
    isInverted?: boolean;
    decorations?: string[];
}): CSSProperties {
    const style: CSSProperties = {};
    if (token.fg) {
        style.color = `rgb(${token.fg})`;
    }
    if (token.bg) {
        style.backgroundColor = `rgb(${token.bg})`;
    }
    if (token.isInverted) {
        const foreground = style.color;
        const background = style.backgroundColor;
        style.color = background ? String(background) : "var(--bg-deep)";
        style.backgroundColor = foreground ? String(foreground) : "var(--fg)";
    }
    for (const decoration of token.decorations ?? []) {
        if (decoration === "bold") {
            style.fontWeight = 600;
        } else if (decoration === "dim") {
            style.opacity = 0.65;
        } else if (decoration === "italic") {
            style.fontStyle = "italic";
        } else if (decoration === "underline") {
            style.textDecoration = "underline";
        } else if (decoration === "strikethrough") {
            style.textDecoration = style.textDecoration
                ? `${style.textDecoration} line-through` : "line-through";
        }
    }
    return style;
}
