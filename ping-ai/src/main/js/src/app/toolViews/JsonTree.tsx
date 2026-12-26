import { JsonView, defaultStyles } from "react-json-view-lite";
import "react-json-view-lite/dist/index.css";
import ResizableBox from "../ResizableBox";

const JSON_STYLE = {
    ...defaultStyles,
    container: "json-viewer",
};

export default function JsonTree({value, frame = true, className = ""}: {
    value: unknown;
    frame?: boolean;
    className?: string;
}) {
    const boxClass = frame
        ? "rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)]"
        : "";
    if (value === null || typeof value !== "object") {
        return (
            <ResizableBox
                minHeight={36}
                className={`${boxClass} ${className}`}
            >
                <pre className={`m-0 whitespace-pre-wrap break-words font-mono text-[12px] leading-[20px] ${
                    frame ? "px-3 py-2.5 sm:px-2.5 sm:py-2 sm:text-[11px]" : "px-0 py-0.5"
                } text-[var(--fg-muted)]`}>
                    {String(value)}
                </pre>
            </ResizableBox>
        );
    }
    return (
        <ResizableBox
            minHeight={44}
            className={`${boxClass} ${className}`}
        >
            <div className={`json-viewer-wrap font-mono text-[11px] leading-5 ${frame ? "px-2 py-2" : "px-0 py-0.5"}`}>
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
