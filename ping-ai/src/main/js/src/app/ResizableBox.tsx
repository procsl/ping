import {
    useCallback,
    useEffect,
    useLayoutEffect,
    useRef,
    useState,
    type CSSProperties,
    type KeyboardEvent,
    type PointerEvent,
    type ReactNode,
    type RefObject,
} from "react";

type Props = {
    children: ReactNode;
    className?: string;
    contentClassName?: string;
    minHeight?: number;
    maxHeight?: number;
    scrollRef?: RefObject<HTMLDivElement | null>;
    onHeightChange?: (height: number) => void;
};

function defaultMaxHeight(): number {
    if (typeof window === "undefined") {
        return 420;
    }
    return Math.max(240, Math.floor(window.innerHeight * 0.7));
}

function clamp(value: number, min: number, max: number): number {
    return Math.min(max, Math.max(min, value));
}

export default function ResizableBox({
    children,
    className = "",
    contentClassName = "",
    minHeight = 44,
    maxHeight,
    scrollRef,
    onHeightChange,
}: Props) {
    const [autoHeight, setAutoHeight] = useState(minHeight);
    const [manualHeight, setManualHeight] = useState<number | null>(null);
    const [viewportMax, setViewportMax] = useState(() => maxHeight ?? defaultMaxHeight());
    const measureRef = useRef<HTMLDivElement>(null);
    const scrollContainerRef = useRef<HTMLDivElement | null>(null);
    const dragRef = useRef<{startY: number; startHeight: number} | null>(null);

    useEffect(() => {
        if (maxHeight !== undefined) {
            setViewportMax(maxHeight);
            return;
        }
        const update = () => setViewportMax(defaultMaxHeight());
        update();
        window.addEventListener("resize", update);
        return () => window.removeEventListener("resize", update);
    }, [maxHeight]);

    useLayoutEffect(() => {
        const node = measureRef.current;
        if (!node) {
            return;
        }
        const update = () => {
            const next = Math.ceil(node.getBoundingClientRect().height);
            setAutoHeight(Math.max(minHeight, next));
        };
        update();
        const observer = new ResizeObserver(update);
        observer.observe(node);
        return () => observer.disconnect();
    }, [minHeight]);

    const height = clamp(manualHeight ?? autoHeight, minHeight, viewportMax);

    useEffect(() => {
        onHeightChange?.(height);
    }, [height, onHeightChange]);

    const setScrollRef = useCallback((node: HTMLDivElement | null) => {
        scrollContainerRef.current = node;
        if (scrollRef) {
            scrollRef.current = node;
        }
    }, [scrollRef]);

    const onPointerDown = (event: PointerEvent<HTMLButtonElement>) => {
        event.preventDefault();
        event.currentTarget.setPointerCapture(event.pointerId);
        dragRef.current = {
            startY: event.clientY,
            startHeight: height,
        };
    };

    const onPointerMove = (event: PointerEvent<HTMLButtonElement>) => {
        const drag = dragRef.current;
        if (!drag) {
            return;
        }
        const next = clamp(drag.startHeight + event.clientY - drag.startY, minHeight, viewportMax);
        setManualHeight(next);
    };

    const endDrag = (event: PointerEvent<HTMLButtonElement>) => {
        dragRef.current = null;
        if (event.currentTarget.hasPointerCapture(event.pointerId)) {
            event.currentTarget.releasePointerCapture(event.pointerId);
        }
    };

    const onKeyDown = (event: KeyboardEvent<HTMLButtonElement>) => {
        if (event.key === "ArrowUp") {
            event.preventDefault();
            setManualHeight(clamp(height - 24, minHeight, viewportMax));
        } else if (event.key === "ArrowDown") {
            event.preventDefault();
            setManualHeight(clamp(height + 24, minHeight, viewportMax));
        } else if (event.key === "Home") {
            event.preventDefault();
            setManualHeight(null);
        }
    };

    const style = {height: `${height}px`} as CSSProperties;
    return (
        <div className={`relative ${className}`} style={style}>
            <div
                ref={setScrollRef}
                className={`scrollbar-thin h-full overflow-auto ${contentClassName}`}
            >
                <div ref={measureRef} className="pb-3">{children}</div>
            </div>
            <button
                type="button"
                aria-label="调整结果区域高度"
                title="拖动调整高度，双击恢复自适应"
                onPointerDown={onPointerDown}
                onPointerMove={onPointerMove}
                onPointerUp={endDrag}
                onPointerCancel={endDrag}
                onDoubleClick={() => setManualHeight(null)}
                onKeyDown={onKeyDown}
                className="group absolute bottom-0 left-1/2 z-20 flex h-4 w-16 -translate-x-1/2 cursor-ns-resize touch-none items-center justify-center rounded-t-[6px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg-muted)] focus:outline-none focus-visible:ring-2 focus-visible:ring-[var(--border)]"
            >
                <span className="h-0.5 w-6 rounded-full bg-current opacity-60 group-hover:opacity-90"/>
            </button>
        </div>
    );
}
