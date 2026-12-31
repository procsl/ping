import { useRef, type ReactNode } from "react";
import { useVirtualizer } from "@tanstack/react-virtual";
import ResizableBox from "../ResizableBox";

type Props<T> = {
    items: T[];
    estimateSize: number;
    renderItem: (item: T, index: number) => ReactNode;
    getKey?: (item: T, index: number) => string | number;
    frame?: boolean;
    className?: string;
};

export default function VirtualList<T>({
    items,
    estimateSize,
    renderItem,
    getKey,
    frame = true,
    className = "",
}: Props<T>) {
    const scrollRef = useRef<HTMLDivElement | null>(null);
    const virtualizer = useVirtualizer({
        count: items.length,
        getScrollElement: () => scrollRef.current,
        estimateSize: () => estimateSize,
        overscan: 8,
    });
    return (
        <ResizableBox
            minHeight={Math.min(48, Math.max(24, items.length * estimateSize))}
            scrollRef={scrollRef}
            className={`${frame ? "rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)]" : ""} ${className}`}
        >
            <div style={{height: virtualizer.getTotalSize(), position: "relative", width: "100%"}}>
                {virtualizer.getVirtualItems().map(row => {
                    const item = items[row.index];
                    return (
                        <div
                            key={getKey ? getKey(item, row.index) : row.key}
                            ref={virtualizer.measureElement}
                            data-index={row.index}
                            style={{
                                position: "absolute",
                                top: 0,
                                left: 0,
                                width: "100%",
                                transform: `translateY(${row.start}px)`,
                            }}
                        >
                            {renderItem(item, row.index)}
                        </div>
                    );
                })}
            </div>
        </ResizableBox>
    );
}
