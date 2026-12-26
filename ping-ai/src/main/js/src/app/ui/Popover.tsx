import {
    useLayoutEffect,
    useRef,
    useState,
    type CSSProperties,
    type ReactNode,
    type RefObject,
} from "react";
import { createPortal } from "react-dom";

export type PopoverPlacement =
    "top-start" | "top-end" | "bottom-start" | "bottom-end";

type Position = {
    left: number;
    top?: number;
    bottom?: number;
    width?: number;
    minWidth: number;
    maxHeight: number;
};

type Props = {
    open: boolean;
    onClose: () => void;
    anchorRef: RefObject<HTMLElement | null>;
    placement?: PopoverPlacement;
    matchAnchorWidth?: boolean;
    minWidth?: number;
    maxHeight?: number;
    popoverRef?: RefObject<HTMLDivElement | null>;
    role?: string;
    ariaLabel?: string;
    className?: string;
    style?: CSSProperties;
    children: ReactNode;
};

const VIEWPORT_MARGIN = 8;
const GAP = 6;

export default function Popover({
    open,
    onClose,
    anchorRef,
    placement = "bottom-start",
    matchAnchorWidth = false,
    minWidth,
    maxHeight = 360,
    popoverRef: externalRef,
    role,
    ariaLabel,
    className = "",
    style,
    children,
}: Props) {
    const internalRef = useRef<HTMLDivElement>(null);
    const onCloseRef = useRef(onClose);
    onCloseRef.current = onClose;
    const [position, setPosition] = useState<Position | null>(null);

    useLayoutEffect(() => {
        if (!open) {
            setPosition(null);
            return;
        }
        let frame = 0;

        const update = () => {
            const anchor = anchorRef.current;
            const panel = internalRef.current;
            if (!anchor || !panel) {
                return;
            }
            if (!anchor.isConnected) {
                onCloseRef.current();
                return;
            }
            const rect = anchor.getBoundingClientRect();
            const gap = GAP;
            const spaceBelow =
                window.innerHeight - rect.bottom - gap - VIEWPORT_MARGIN;
            const spaceAbove = rect.top - gap - VIEWPORT_MARGIN;
            const preferTop = placement.startsWith("top");
            const measured = panel.offsetHeight;
            let side: "top" | "bottom" = preferTop ? "top" : "bottom";
            if (
                preferTop &&
                spaceAbove < Math.min(measured, maxHeight) &&
                spaceBelow > spaceAbove
            ) {
                side = "bottom";
            } else if (
                !preferTop &&
                spaceBelow < Math.min(measured, maxHeight) &&
                spaceAbove > spaceBelow
            ) {
                side = "top";
            }
            const available = side === "top" ? spaceAbove : spaceBelow;
            const effectiveMaxHeight = Math.max(
                120,
                Math.min(maxHeight, available),
            );

            const viewportWidth = Math.max(0, window.innerWidth - VIEWPORT_MARGIN * 2);
            const effectiveMinWidth = Math.min(minWidth ?? 0, viewportWidth);
            const width = matchAnchorWidth
                ? Math.min(rect.width, viewportWidth)
                : Math.max(effectiveMinWidth, Math.min(panel.offsetWidth, viewportWidth));
            let left = placement.endsWith("end")
                ? rect.right - width
                : rect.left;
            const minLeft = VIEWPORT_MARGIN;
            const maxLeft = Math.max(
                minLeft,
                window.innerWidth - width - VIEWPORT_MARGIN,
            );
            left = Math.min(Math.max(left, minLeft), maxLeft);

            const next: Position = {
                left,
                maxHeight: effectiveMaxHeight,
                minWidth: effectiveMinWidth,
                width: matchAnchorWidth ? width : undefined,
            };
            if (side === "top") {
                next.bottom = window.innerHeight - rect.top + gap;
            } else {
                next.top = Math.min(
                    rect.bottom + gap,
                    window.innerHeight - VIEWPORT_MARGIN,
                );
            }
            setPosition((previous) =>
                samePosition(previous, next) ? previous : next,
            );
        };

        update();
        const onResizeOrScroll = (event: Event) => {
            if (
                event.type === "scroll" &&
                internalRef.current?.contains(event.target as Node)
            ) {
                return;
            }
            cancelAnimationFrame(frame);
            frame = requestAnimationFrame(update);
        };
        const onPointerDown = (event: PointerEvent) => {
            const target = event.target as Node;
            if (
                internalRef.current?.contains(target) ||
                anchorRef.current?.contains(target)
            ) {
                return;
            }
            if ((target as Element).closest?.("[data-popover-keep-open]")) {
                return;
            }
            onCloseRef.current();
        };
        const onKeyDown = (event: KeyboardEvent) => {
            if (event.key === "Escape") {
                event.preventDefault();
                event.stopPropagation();
                onCloseRef.current();
                anchorRef.current?.focus({ preventScroll: true });
            }
        };

        window.addEventListener("resize", onResizeOrScroll);
        window.addEventListener("scroll", onResizeOrScroll, true);
        document.addEventListener("pointerdown", onPointerDown, true);
        window.addEventListener("keydown", onKeyDown, true);

        let observer: ResizeObserver | null = null;
        if (typeof ResizeObserver !== "undefined" && internalRef.current) {
            observer = new ResizeObserver(update);
            observer.observe(internalRef.current);
        }
        return () => {
            cancelAnimationFrame(frame);
            window.removeEventListener("resize", onResizeOrScroll);
            window.removeEventListener("scroll", onResizeOrScroll, true);
            document.removeEventListener("pointerdown", onPointerDown, true);
            window.removeEventListener("keydown", onKeyDown, true);
            observer?.disconnect();
        };
    }, [anchorRef, matchAnchorWidth, maxHeight, minWidth, open, placement]);

    if (!open) {
        return null;
    }

    return createPortal(
        <div
            ref={(node) => {
                internalRef.current = node;
                if (externalRef) {
                    externalRef.current = node;
                }
            }}
            role={role}
            aria-label={ariaLabel}
            className={`ui-popover animate-message-in ${className}`}
            style={{
                position: "fixed",
                zIndex: 80,
                visibility: position ? "visible" : "hidden",
                left: position?.left ?? 0,
                top: position?.top,
                bottom: position?.bottom,
                width: position?.width,
                minWidth: position?.minWidth ?? minWidth,
                maxWidth: "calc(100vw - 16px)",
                maxHeight: position?.maxHeight ?? maxHeight,
                ...style,
            }}
        >
            {children}
        </div>,
        document.body,
    );
}

function samePosition(a: Position | null, b: Position): boolean {
    return (
        a !== null &&
        a.left === b.left &&
        a.top === b.top &&
        a.bottom === b.bottom &&
        a.width === b.width &&
        a.minWidth === b.minWidth &&
        a.maxHeight === b.maxHeight
    );
}
