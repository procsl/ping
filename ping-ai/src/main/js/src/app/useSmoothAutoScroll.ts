import { useCallback, useEffect, useRef, useState } from "react";

const FOLLOW_EASE = 0.2;
const SNAP_DISTANCE = 1;
const JUMP_VISIBLE_DISTANCE = 64;
const BOTTOM_TOLERANCE = 2;

export function useSmoothAutoScroll(
    resetKey: string | null,
    followKey: string,
    streaming: boolean,
) {
    const viewportRef = useRef<HTMLDivElement | null>(null);
    const scrollToBottomRef = useRef<() => void>(() => undefined);
    const scrollToElementRef = useRef<(element: HTMLElement, offset?: number) => void>(() => undefined);
    const streamingRef = useRef(streaming);
    const [showJump, setShowJump] = useState(false);

    useEffect(() => {
        streamingRef.current = streaming;
    }, [streaming]);

    useEffect(() => {
        const element = viewportRef.current;
        if (!element) return;
        const reducedMotion = window.matchMedia(
            "(prefers-reduced-motion: reduce)").matches;
        let pinned = true;
        let visibleJump = false;
        let frame: number | null = null;
        let lastTop = element.scrollTop;
        let touchY: number | null = null;

        const distanceToBottom = () => Math.max(
            0,
            element.scrollHeight - element.scrollTop - element.clientHeight,
        );

        const updateJump = () => {
            const next = !pinned && distanceToBottom() > JUMP_VISIBLE_DISTANCE;
            if (next === visibleJump) return;
            visibleJump = next;
            setShowJump(next);
        };

        const stop = () => {
            if (frame === null) return;
            cancelAnimationFrame(frame);
            frame = null;
        };

        const jump = () => {
            element.scrollTo({top: element.scrollHeight, behavior: "instant"});
            lastTop = element.scrollTop;
        };

        const step = () => {
            frame = null;
            if (!pinned) return;
            const target = Math.max(0, element.scrollHeight - element.clientHeight);
            const remaining = target - element.scrollTop;
            if (remaining <= SNAP_DISTANCE) {
                if (remaining < 0) jump();
                updateJump();
                return;
            }
            const next = reducedMotion
                ? target
                : Math.min(target, element.scrollTop + Math.max(remaining * FOLLOW_EASE, 1));
            element.scrollTo({top: next, behavior: "instant"});
            lastTop = element.scrollTop;
            updateJump();
            frame = requestAnimationFrame(step);
        };

        const kick = () => {
            if (!pinned || frame !== null) return;
            frame = requestAnimationFrame(step);
        };

        const unpin = () => {
            if (!pinned) return;
            pinned = false;
            stop();
            updateJump();
        };

        const pin = () => {
            pinned = true;
            updateJump();
            kick();
        };

        const scrollToElement = (target: HTMLElement, offset = 20) => {
            unpin();
            const viewportRect = element.getBoundingClientRect();
            const targetRect = target.getBoundingClientRect();
            const maxTop = Math.max(0, element.scrollHeight - element.clientHeight);
            const next = Math.max(0, Math.min(
                maxTop,
                element.scrollTop + targetRect.top - viewportRect.top - offset,
            ));
            element.scrollTo({top: next, behavior: reducedMotion ? "instant" : "smooth"});
        };

        const onScroll = () => {
            const top = element.scrollTop;
            const distance = distanceToBottom();
            if (distance <= BOTTOM_TOLERANCE) {
                if (!pinned) {
                    pinned = true;
                    updateJump();
                }
            } else if (pinned && distance > JUMP_VISIBLE_DISTANCE && top < lastTop - 1) {
                pinned = false;
                stop();
            }
            lastTop = top;
            updateJump();
        };

        const onWheel = (event: WheelEvent) => {
            if (event.deltaY < 0) unpin();
        };

        const onTouchStart = (event: TouchEvent) => {
            touchY = event.touches[0]?.clientY ?? null;
        };

        const onTouchMove = (event: TouchEvent) => {
            const y = event.touches[0]?.clientY;
            if (y == null || touchY == null) return;
            if (y > touchY + 1) unpin();
            touchY = y;
        };

        const onKeyDown = (event: KeyboardEvent) => {
            if (event.key !== "ArrowUp"
                && event.key !== "PageUp"
                && event.key !== "Home") {
                return;
            }
            const target = event.target as HTMLElement | null;
            if (target?.closest("textarea, input, [contenteditable='true']")) {
                return;
            }
            unpin();
        };

        const onClick = (event: MouseEvent) => {
            const target = event.target as HTMLElement | null;
            const summary = target?.closest("summary");
            const details = summary?.closest("details");
            if (!details || details.open) return;
            unpin();
        };

        const onResize = () => {
            if (pinned) {
                if (streamingRef.current) {
                    kick();
                } else {
                    jump();
                }
            }
            updateJump();
        };

        const observer = new ResizeObserver(onResize);
        observer.observe(element);
        const content = element.firstElementChild;
        if (content) observer.observe(content);
        element.addEventListener("scroll", onScroll, {passive: true});
        element.addEventListener("wheel", onWheel, {passive: true});
        element.addEventListener("touchstart", onTouchStart, {passive: true});
        element.addEventListener("touchmove", onTouchMove, {passive: true});
        element.addEventListener("click", onClick);
        window.addEventListener("keydown", onKeyDown);

        jump();
        updateJump();
        scrollToBottomRef.current = pin;
        scrollToElementRef.current = scrollToElement;

        return () => {
            stop();
            observer.disconnect();
            element.removeEventListener("scroll", onScroll);
            element.removeEventListener("wheel", onWheel);
            element.removeEventListener("touchstart", onTouchStart);
            element.removeEventListener("touchmove", onTouchMove);
            element.removeEventListener("click", onClick);
            window.removeEventListener("keydown", onKeyDown);
            scrollToBottomRef.current = () => undefined;
            scrollToElementRef.current = () => undefined;
        };
    }, [resetKey]);

    useEffect(() => {
        if (!followKey) return;
        scrollToBottomRef.current();
    }, [followKey]);

    const scrollToBottom = useCallback(() => {
        scrollToBottomRef.current();
    }, []);

    const scrollToElement = useCallback((target: HTMLElement, offset?: number) => {
        scrollToElementRef.current(target, offset);
    }, []);

    return {viewportRef, showJump, scrollToBottom, scrollToElement};
}
