import {
    useCallback,
    useEffect,
    useMemo,
    useRef,
    useState,
    useSyncExternalStore,
} from "react";
import type {
    CSSProperties,
    KeyboardEvent as ReactKeyboardEvent,
    PointerEvent as ReactPointerEvent,
    RefObject,
} from "react";

export type TurnEntry = {
    id: string;
    title: string;
};

type Props = {
    turns: TurnEntry[];
    viewportRef: RefObject<HTMLDivElement | null>;
    onSelectTurn: (messageId: string) => void;
};

const COMPACT_QUERY = "(max-width: 767px), (pointer: coarse)";
const HIDE_DELAY = 1400;
const WHEEL_THRESHOLD = 24;

let sharedAudioContext: AudioContext | null = null;

function ensureAudioContext(): AudioContext | null {
    if (typeof window === "undefined") {
        return null;
    }
    try {
        const Ctor = window.AudioContext
            ?? (window as typeof window & {webkitAudioContext?: typeof AudioContext}).webkitAudioContext;
        if (!Ctor) {
            return null;
        }
        if (!sharedAudioContext || sharedAudioContext.state === "closed") {
            sharedAudioContext = new Ctor();
        }
        if (sharedAudioContext.state === "suspended") {
            void sharedAudioContext.resume().catch(() => undefined);
        }
        return sharedAudioContext;
    } catch {
        return null;
    }
}

function playRatchetClick(accent = false): void {
    const ctx = ensureAudioContext();
    if (!ctx) {
        return;
    }
    try {
        const now = ctx.currentTime;
        const oscillator = ctx.createOscillator();
        const gain = ctx.createGain();
        oscillator.type = "triangle";
        oscillator.frequency.setValueAtTime(accent ? 250 : 210, now);
        oscillator.frequency.exponentialRampToValueAtTime(95, now + 0.05);
        gain.gain.setValueAtTime(0.0001, now);
        gain.gain.exponentialRampToValueAtTime(accent ? 0.055 : 0.04, now + 0.004);
        gain.gain.exponentialRampToValueAtTime(0.0001, now + 0.065);
        oscillator.connect(gain);
        gain.connect(ctx.destination);
        oscillator.start(now);
        oscillator.stop(now + 0.08);

        const sampleCount = Math.max(1, Math.floor(ctx.sampleRate * 0.028));
        const buffer = ctx.createBuffer(1, sampleCount, ctx.sampleRate);
        const data = buffer.getChannelData(0);
        for (let index = 0; index < sampleCount; index += 1) {
            data[index] = (Math.random() * 2 - 1) * (1 - index / sampleCount);
        }
        const noise = ctx.createBufferSource();
        noise.buffer = buffer;
        const filter = ctx.createBiquadFilter();
        filter.type = "highpass";
        filter.frequency.value = 1500;
        const noiseGain = ctx.createGain();
        noiseGain.gain.setValueAtTime(accent ? 0.045 : 0.03, now);
        noiseGain.gain.exponentialRampToValueAtTime(0.0001, now + 0.028);
        noise.connect(filter);
        filter.connect(noiseGain);
        noiseGain.connect(ctx.destination);
        noise.start(now);
        noise.stop(now + 0.035);
    } catch {
        /* noop */
    }
}

function fireVibration(duration: number): void {
    try {
        if (typeof navigator !== "undefined" && typeof navigator.vibrate === "function") {
            navigator.vibrate(duration);
        }
    } catch {
        /* noop */
    }
}

function clamp(value: number, min: number, max: number): number {
    return Math.max(min, Math.min(max, value));
}

function ratchetPosition(start: number, target: number, progress: number): number {
    const distance = target - start;
    if (Math.abs(distance) < 0.0001) {
        return target;
    }
    const direction = Math.sign(distance);
    const scale = Math.min(1, Math.abs(distance));
    const windup = start - direction * 0.07 * scale;
    const overshoot = target + direction * 0.11 * scale;
    if (progress < 0.18) {
        const local = progress / 0.18;
        return start + (windup - start) * (1 - Math.pow(1 - local, 2));
    }
    if (progress < 0.72) {
        const local = (progress - 0.18) / 0.54;
        return windup + (overshoot - windup) * (1 - Math.pow(1 - local, 3));
    }
    const local = (progress - 0.72) / 0.28;
    return overshoot + (target - overshoot) * (1 - Math.pow(1 - local, 3));
}

function truncateLabel(value: string, max: number): string {
    return value.length <= max ? value : `${value.slice(0, max)}…`;
}

function useCompact(): boolean {
    return useSyncExternalStore(
        onChange => {
            const media = window.matchMedia(COMPACT_QUERY);
            media.addEventListener("change", onChange);
            return () => media.removeEventListener("change", onChange);
        },
        () => window.matchMedia(COMPACT_QUERY).matches,
        () => false,
    );
}

function usePrefersReducedMotion(): boolean {
    return useSyncExternalStore(
        onChange => {
            const media = window.matchMedia("(prefers-reduced-motion: reduce)");
            media.addEventListener("change", onChange);
            return () => media.removeEventListener("change", onChange);
        },
        () => window.matchMedia("(prefers-reduced-motion: reduce)").matches,
        () => false,
    );
}

export default function TurnRail({turns, viewportRef, onSelectTurn}: Props) {
    const compact = useCompact();
    const reducedMotion = usePrefersReducedMotion();
    const rowHeight = compact ? 40 : 36;
    const labelMax = compact ? 16 : 24;
    const count = turns.length;

    const [activeTurnId, setActiveTurnId] = useState<string | null>(null);
    const [position, setPosition] = useState(() => Math.max(0, count - 1));
    const [active, setActive] = useState(false);

    const zoneRef = useRef<HTMLDivElement>(null);
    const triggerRef = useRef<HTMLDivElement>(null);
    const wheelRef = useRef<HTMLDivElement>(null);
    const positionRef = useRef(position);
    const targetIndexRef = useRef(Math.max(0, count - 1));
    const animFrameRef = useRef<number | null>(null);
    const dragRef = useRef<{
        pointerId: number;
        startY: number;
        startPosition: number;
        moved: boolean;
        pointerType: string;
    } | null>(null);
    const detentIndexRef = useRef(-1);
    const hoverRef = useRef(false);
    const focusedRef = useRef(false);
    const activeRef = useRef(false);
    const hideTimerRef = useRef<number | null>(null);
    const wheelAccumRef = useRef(0);
    const rowHeightRef = useRef(rowHeight);
    rowHeightRef.current = rowHeight;
    const countRef = useRef(count);
    countRef.current = count;
    const turnsRef = useRef(turns);
    turnsRef.current = turns;
    const onSelectRef = useRef(onSelectTurn);
    onSelectRef.current = onSelectTurn;

    const currentIndex = useMemo(() => {
        if (count === 0) {
            return -1;
        }
        const index = activeTurnId
            ? turns.findIndex(turn => turn.id === activeTurnId)
            : -1;
        return index >= 0 ? index : count - 1;
    }, [activeTurnId, count, turns]);
    const turnIdsKey = turns.map(turn => turn.id).join("|");

    useEffect(() => {
        const viewport = viewportRef.current;
        if (!viewport) {
            return;
        }
        let frame: number | null = null;
        const update = () => {
            frame = null;
            const elements = Array.from(
                viewport.querySelectorAll<HTMLElement>("[data-turn-id]"),
            );
            if (elements.length === 0) {
                setActiveTurnId(null);
                return;
            }
            const threshold = viewport.getBoundingClientRect().top
                + Math.min(180, viewport.clientHeight * 0.32);
            let currentId = elements[0].dataset.turnId ?? null;
            for (const element of elements) {
                if (element.getBoundingClientRect().top <= threshold) {
                    currentId = element.dataset.turnId ?? currentId;
                } else {
                    break;
                }
            }
            setActiveTurnId(previous => previous === currentId ? previous : currentId);
        };
        const schedule = () => {
            if (frame !== null) {
                return;
            }
            frame = window.requestAnimationFrame(update);
        };
        update();
        viewport.addEventListener("scroll", schedule, {passive: true});
        window.addEventListener("resize", schedule);
        return () => {
            if (frame !== null) {
                window.cancelAnimationFrame(frame);
            }
            viewport.removeEventListener("scroll", schedule);
            window.removeEventListener("resize", schedule);
        };
    }, [turnIdsKey, viewportRef]);

    const clearHideTimer = useCallback(() => {
        if (hideTimerRef.current !== null) {
            window.clearTimeout(hideTimerRef.current);
            hideTimerRef.current = null;
        }
    }, []);

    const activate = useCallback(() => {
        clearHideTimer();
        if (!activeRef.current) {
            activeRef.current = true;
            setActive(true);
        }
    }, [clearHideTimer]);

    const deactivate = useCallback(() => {
        clearHideTimer();
        if (activeRef.current) {
            activeRef.current = false;
            setActive(false);
        }
    }, [clearHideTimer]);

    const scheduleHide = useCallback((delay = HIDE_DELAY) => {
        clearHideTimer();
        hideTimerRef.current = window.setTimeout(() => {
            hideTimerRef.current = null;
            if (!hoverRef.current && !focusedRef.current && !dragRef.current) {
                activeRef.current = false;
                setActive(false);
            }
        }, delay);
    }, [clearHideTimer]);

    const cancelAnimation = useCallback(() => {
        if (animFrameRef.current !== null) {
            window.cancelAnimationFrame(animFrameRef.current);
            animFrameRef.current = null;
        }
    }, []);

    const animateTo = useCallback((target: number, duration = 360) => {
        const total = countRef.current;
        const destination = clamp(Math.round(target), 0, Math.max(0, total - 1));
        targetIndexRef.current = destination;
        cancelAnimation();
        const start = positionRef.current;
        if (reducedMotion || Math.abs(destination - start) < 0.0005) {
            positionRef.current = destination;
            setPosition(destination);
            return;
        }
        const effective = Math.max(
            160,
            duration * clamp(Math.abs(destination - start), 0.4, 1.25),
        );
        const startTime = performance.now();
        const frame = (now: number) => {
            const progress = Math.min(1, (now - startTime) / effective);
            const value = ratchetPosition(start, destination, progress);
            positionRef.current = value;
            setPosition(value);
            if (progress < 1) {
                animFrameRef.current = window.requestAnimationFrame(frame);
            } else {
                animFrameRef.current = null;
                positionRef.current = destination;
                setPosition(destination);
            }
        };
        animFrameRef.current = window.requestAnimationFrame(frame);
    }, [cancelAnimation, reducedMotion]);

    useEffect(() => {
        if (count < 2 || dragRef.current) {
            return;
        }
        const index = clamp(currentIndex, 0, count - 1);
        if (targetIndexRef.current === index) {
            return;
        }
        if (animFrameRef.current !== null) {
            return;
        }
        const distance = Math.abs(positionRef.current - index);
        if (distance > 2.5) {
            targetIndexRef.current = index;
            cancelAnimation();
            positionRef.current = index;
            setPosition(index);
        } else {
            animateTo(index, 300);
        }
    }, [animateTo, cancelAnimation, count, currentIndex]);

    useEffect(() => {
        if (count > 0) {
            targetIndexRef.current = clamp(targetIndexRef.current, 0, count - 1);
            if (positionRef.current > count - 1) {
                positionRef.current = count - 1;
                setPosition(count - 1);
            }
        }
    }, [count]);

    useEffect(() => () => {
        clearHideTimer();
        cancelAnimation();
    }, [cancelAnimation, clearHideTimer]);

    const stepBy = useCallback((direction: number, source: "wheel" | "key" = "wheel") => {
        const total = countRef.current;
        if (total < 2) {
            return;
        }
        const current = clamp(targetIndexRef.current, 0, total - 1);
        const next = clamp(current + direction, 0, total - 1);
        if (next === current) {
            playRatchetClick(false);
            fireVibration(5);
            return;
        }
        ensureAudioContext();
        animateTo(next, 380);
        playRatchetClick(true);
        fireVibration(source === "key" ? 9 : 10);
        const entry = turnsRef.current[next];
        if (entry) {
            onSelectRef.current(entry.id);
        }
    }, [animateTo]);

    const handleWheel = useCallback((event: WheelEvent) => {
        if (countRef.current < 2 || event.ctrlKey) {
            return;
        }
        event.preventDefault();
        ensureAudioContext();
        activate();
        if (!hoverRef.current && !focusedRef.current) {
            scheduleHide();
        }
        let delta = event.deltaY;
        if (event.deltaMode === 1) {
            delta *= 16;
        } else if (event.deltaMode === 2) {
            delta *= rowHeightRef.current * 3;
        }
        wheelAccumRef.current += delta;
        if (Math.abs(wheelAccumRef.current) >= WHEEL_THRESHOLD) {
            const direction = Math.sign(wheelAccumRef.current);
            wheelAccumRef.current = 0;
            stepBy(direction, "wheel");
        }
    }, [activate, scheduleHide, stepBy]);

    useEffect(() => {
        const zone = zoneRef.current;
        if (!zone || count < 2) {
            return;
        }
        zone.addEventListener("wheel", handleWheel, {passive: false});
        return () => zone.removeEventListener("wheel", handleWheel);
    }, [count, handleWheel]);

    const handleTriggerEnter = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        if (event.pointerType === "touch") {
            return;
        }
        hoverRef.current = true;
        ensureAudioContext();
        activate();
    }, [activate]);

    const handleZoneLeave = useCallback(() => {
        hoverRef.current = false;
        if (!dragRef.current) {
            deactivate();
        }
    }, [deactivate]);

    const handleZoneDown = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        if (event.pointerType === "mouse" && event.button !== 0) {
            return;
        }
        event.preventDefault();
        ensureAudioContext();
        activate();
        clearHideTimer();
        cancelAnimation();
        const total = countRef.current;
        targetIndexRef.current = clamp(Math.round(positionRef.current), 0, Math.max(0, total - 1));
        dragRef.current = {
            pointerId: event.pointerId,
            startY: event.clientY,
            startPosition: positionRef.current,
            moved: false,
            pointerType: event.pointerType,
        };
        detentIndexRef.current = targetIndexRef.current;
        try {
            triggerRef.current?.setPointerCapture(event.pointerId);
        } catch {
            /* noop */
        }
    }, [activate, cancelAnimation, clearHideTimer]);

    const handleZoneMove = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        const drag = dragRef.current;
        if (!drag || drag.pointerId !== event.pointerId) {
            return;
        }
        const deltaY = event.clientY - drag.startY;
        if (!drag.moved && Math.abs(deltaY) < 4) {
            return;
        }
        drag.moved = true;
        const total = countRef.current;
        const raw = clamp(
            drag.startPosition - deltaY / rowHeightRef.current,
            0,
            Math.max(0, total - 1),
        );
        positionRef.current = raw;
        setPosition(raw);
        const nearest = clamp(Math.round(raw), 0, Math.max(0, total - 1));
        targetIndexRef.current = nearest;
        if (nearest !== detentIndexRef.current) {
            detentIndexRef.current = nearest;
            playRatchetClick(false);
            fireVibration(7);
        }
    }, []);

    const finishDrag = useCallback((event: ReactPointerEvent<HTMLDivElement>, cancelled: boolean) => {
        const drag = dragRef.current;
        if (!drag || drag.pointerId !== event.pointerId) {
            return;
        }
        dragRef.current = null;
        try {
            triggerRef.current?.releasePointerCapture(event.pointerId);
        } catch {
            /* noop */
        }
        const total = countRef.current;
        if (cancelled) {
            animateTo(positionRef.current, 260);
            if (drag.pointerType !== "mouse") {
                scheduleHide(500);
            }
            return;
        }
        let target = clamp(Math.round(positionRef.current), 0, Math.max(0, total - 1));
        if (!drag.moved) {
            const wheel = wheelRef.current;
            if (wheel) {
                const rect = wheel.getBoundingClientRect();
                const centerY = rect.top + rect.height / 2;
                const clicked = Math.round(
                    positionRef.current + (event.clientY - centerY) / rowHeightRef.current,
                );
                target = clamp(clicked, 0, Math.max(0, total - 1));
            }
        }
        targetIndexRef.current = target;
        detentIndexRef.current = target;
        animateTo(target, 340);
        ensureAudioContext();
        playRatchetClick(true);
        fireVibration(drag.moved ? 10 : 9);
        const entry = turnsRef.current[target];
        if (entry) {
            onSelectRef.current(entry.id);
        }
        if (drag.pointerType !== "mouse") {
            hoverRef.current = false;
            scheduleHide(700);
        }
    }, [animateTo, scheduleHide]);

    const handleZoneUp = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        finishDrag(event, false);
    }, [finishDrag]);

    const handleZoneCancel = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        finishDrag(event, true);
    }, [finishDrag]);

    const handleFocus = useCallback(() => {
        focusedRef.current = true;
        activate();
    }, [activate]);

    const handleBlur = useCallback(() => {
        focusedRef.current = false;
        if (!dragRef.current) {
            deactivate();
        }
    }, [deactivate]);

    const handleKeyDown = useCallback((event: ReactKeyboardEvent<HTMLDivElement>) => {
        if (event.key === "ArrowUp" || event.key === "ArrowDown") {
            event.preventDefault();
            const direction = event.key === "ArrowUp" ? -1 : 1;
            stepBy(direction, "key");
            return;
        }
        if (event.key === "Enter" || event.key === " ") {
            event.preventDefault();
            const total = countRef.current;
            const target = clamp(Math.round(positionRef.current), 0, Math.max(0, total - 1));
            const entry = turnsRef.current[target];
            if (!entry) {
                return;
            }
            ensureAudioContext();
            playRatchetClick(true);
            fireVibration(8);
            onSelectRef.current(entry.id);
        }
    }, [stepBy]);

    if (count < 2) {
        return null;
    }

    const activeIndex = clamp(Math.round(position), 0, count - 1);
    const start = Math.max(0, Math.floor(position) - 2);
    const end = Math.min(count - 1, Math.ceil(position) + 2);
    const rows: Array<{
        index: number;
        entry: TurnEntry;
        role: "active" | "prev" | "next" | "ghost";
        style: CSSProperties;
    }> = [];
    for (let index = start; index <= end; index += 1) {
        const entry = turns[index];
        if (!entry) {
            continue;
        }
        const delta = index - position;
        const role: "active" | "prev" | "next" | "ghost" = index === activeIndex
            ? "active"
            : Math.abs(index - activeIndex) === 1
                ? (index < activeIndex ? "prev" : "next")
                : "ghost";
        rows.push({
            index,
            entry,
            role,
            style: {
                height: rowHeight,
                transform: `translate3d(0, ${(1 + delta) * rowHeight}px, 0)`,
            },
        });
    }

    if (compact) {
        return null;
    }

    const activeEntry = turns[activeIndex];
    const ariaActiveId = activeEntry ? `turn-wheel-option-${activeEntry.id}` : undefined;

    return (
        <div
            ref={zoneRef}
            className="turn-wheel-zone absolute right-0 top-1/2 z-10 -translate-y-1/2 select-none"
            style={{
                paddingLeft: compact ? 250 : 350,
                paddingRight: compact ? 6 : 5,
                pointerEvents: active ? "auto" : "none",
            }}
            data-active={active ? "true" : "false"}
            onPointerLeave={handleZoneLeave}
            onPointerDown={handleZoneDown}
            onPointerMove={handleZoneMove}
            onPointerUp={handleZoneUp}
            onPointerCancel={handleZoneCancel}
        >
            <div
                ref={triggerRef}
                className="turn-wheel-trigger flex items-center justify-end"
                style={{
                    pointerEvents: "auto",
                    touchAction: "none",
                    paddingTop: compact ? 12 : 10,
                    paddingBottom: compact ? 12 : 10,
                    paddingLeft: compact ? 18 : 14,
                }}
                onPointerEnter={handleTriggerEnter}
            >
                <div
                    ref={wheelRef}
                    className="turn-wheel relative"
                    style={{
                        width: 28,
                        height: rowHeight * 3,
                    }}
                    role="listbox"
                    aria-label="切换对话轮次"
                    aria-activedescendant={ariaActiveId}
                    tabIndex={0}
                    onFocus={handleFocus}
                    onBlur={handleBlur}
                    onKeyDown={handleKeyDown}
                >
                    {rows.map(({index, entry, role, style}) => (
                        <div
                            key={entry.id}
                            id={`turn-wheel-option-${entry.id}`}
                            role="option"
                            aria-selected={index === activeIndex}
                            data-role={role}
                            className="turn-wheel-row absolute right-0 flex items-center justify-end"
                            style={style}
                        >
                            <span className="turn-wheel-label pointer-events-none absolute right-full mr-3 whitespace-nowrap text-[14px] leading-none tracking-[0.005em] sm:text-[13px]">
                                {truncateLabel(entry.title, labelMax)}
                            </span>
                            <span className="turn-wheel-tick block h-[3px] shrink-0 rounded-full"/>
                        </div>
                    ))}
                </div>
            </div>
        </div>
    );
}
