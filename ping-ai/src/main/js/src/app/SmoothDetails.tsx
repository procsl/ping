import { useEffect, useRef, useState, type ReactNode } from "react";

type Props = {
    open?: boolean;
    defaultOpen?: boolean;
    onOpenChange?: (open: boolean) => void;
    summary: ReactNode;
    children: ReactNode;
    className?: string;
    summaryClassName?: string;
    durationMs?: number;
};

export default function SmoothDetails({
    open,
    defaultOpen = false,
    onOpenChange,
    summary,
    children,
    className,
    summaryClassName,
    durationMs = 220,
}: Props) {
    const controlled = open !== undefined;
    const [innerOpen, setInnerOpen] = useState(defaultOpen);
    const logicalOpen = controlled ? open : innerOpen;
    const [rendered, setRendered] = useState(defaultOpen);
    const [expanded, setExpanded] = useState(defaultOpen);
    const renderedRef = useRef(rendered);

    useEffect(() => {
        renderedRef.current = rendered;
    }, [rendered]);

    useEffect(() => {
        if (logicalOpen) {
            setRendered(true);
            let innerFrame = 0;
            const outerFrame = requestAnimationFrame(() => {
                innerFrame = requestAnimationFrame(() => setExpanded(true));
            });
            return () => {
                cancelAnimationFrame(outerFrame);
                cancelAnimationFrame(innerFrame);
            };
        }
        setExpanded(false);
        if (!renderedRef.current) {
            return;
        }
        const timer = window.setTimeout(() => setRendered(false), durationMs);
        return () => window.clearTimeout(timer);
    }, [logicalOpen, durationMs]);

    const toggle = (event: React.MouseEvent<HTMLElement>) => {
        event.preventDefault();
        const next = !logicalOpen;
        onOpenChange?.(next);
        if (!controlled) {
            setInnerOpen(next);
        }
    };

    return (
        <details
            open={rendered}
            data-open={logicalOpen ? "true" : "false"}
            className={`smooth-details${className ? ` ${className}` : ""}`}
        >
            <summary
                onClick={toggle}
                aria-expanded={logicalOpen}
                className={summaryClassName}
            >
                {summary}
            </summary>
            <div
                data-expanded={expanded ? "true" : "false"}
                className="details-collapse"
                style={{transitionDuration: `${durationMs}ms`}}
            >
                <div className="details-collapse-inner">
                    {children}
                </div>
            </div>
        </details>
    );
}
