import { JsonView, defaultStyles } from "react-json-view-lite";
import "react-json-view-lite/dist/index.css";
import ResizableBox from "../ResizableBox";

const JSON_STYLE = {
    ...defaultStyles,
    container: "json-viewer",
};

export default function JsonTree({value, className = ""}: {
    value: unknown;
    className?: string;
}) {
    if (value === null || typeof value !== "object") {
        return (
            <ResizableBox
                minHeight={36}
                className={`rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] ${className}`}
            >
                <pre className="whitespace-pre-wrap break-words px-3 py-2.5 font-mono text-[12px] leading-[20px] text-[var(--fg-muted)] sm:px-2.5 sm:py-2 sm:text-[11px]">
                    {String(value)}
                </pre>
            </ResizableBox>
        );
    }
    return (
        <ResizableBox
            minHeight={44}
            className={`rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] ${className}`}
        >
            <div className="json-viewer-wrap px-2 py-2 font-mono text-[11px] leading-5">
                <JsonView
                    data={value as Record<string, unknown> | unknown[]}
                    style={JSON_STYLE}
                    shouldExpandNode={level => level < 2}
                    clickToExpandNode
                    compactTopLevel
                />
            </div>
        </ResizableBox>
    );
}
