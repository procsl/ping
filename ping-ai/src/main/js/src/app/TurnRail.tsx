import {
    useCallback,
    useEffect,
    useLayoutEffect,
    useMemo,
    useRef,
    useState,
    useSyncExternalStore,
} from "react";
import type {
    CSSProperties,
    MouseEvent as ReactMouseEvent,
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

type RailConfig = {
    tickWidth: {min: number; max: number};
    tickHeight: number;
    margin: number;
    strengthRadius: number;
    shiftAmp: number;
    shiftRadius: number;
    labelThreshold: number;
    railLabelMax: number;
    maxEntries: number;
    rightOffset: number;
    zonePadLeft: number;
    triggerPadLeft: number;
    triggerPadY: number;
};

const DESKTOP_CONFIG: RailConfig = {
    tickWidth: {min: 8, max: 22},
    tickHeight: 2.5,
    margin: 4,
    strengthRadius: 30,
    shiftAmp: 28.5,
    shiftRadius: 30,
    labelThreshold: 0.65,
    railLabelMax: 24,
    maxEntries: 40,
    rightOffset: 5,
    zonePadLeft: 350,
    triggerPadLeft: 16,
    triggerPadY: 14,
};

const COMPACT_CONFIG: RailConfig = {
    tickWidth: {min: 6, max: 20},
    tickHeight: 3,
    margin: 7,
    strengthRadius: 58,
    shiftAmp: 24,
    shiftRadius: 34,
    labelThreshold: 0.55,
    railLabelMax: 16,
    maxEntries: 24,
    rightOffset: 6,
    zonePadLeft: 250,
    triggerPadLeft: 18,
    triggerPadY: 24,
};

const COMPACT_QUERY = "(max-width: 767px), (pointer: coarse)";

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

function truncateLabel(value: string, max: number): string {
    return value.length <= max ? value : `${value.slice(0, max)}…`;
}

function buildRailVars(config: RailConfig): CSSProperties {
    return {
        "--turn-mid": "0",
        "--turn-step": String(config.tickHeight + config.margin * 2),
    } as CSSProperties;
}

function buildItemStyle(index: number, count: number, config: RailConfig): CSSProperties {
    const mid = (count - 1) / 2;
    return {
        marginTop: config.margin,
        marginBottom: config.margin,
        "--turn-index": String(index),
        "--turn-mid": String(mid),
        "--turn-step": String(config.tickHeight + config.margin * 2),
        "--turn-dy": "calc(var(--turn-cursor, 0) - (var(--turn-index, 0) - var(--turn-mid, 0)) * var(--turn-step, 1))",
        "--turn-adist": "max(var(--turn-dy), calc(-1 * var(--turn-dy)))",
        "--turn-t": `clamp(0, calc(var(--turn-adist) / ${config.strengthRadius}), 1)`,
        "--turn-c1": "cos(calc(var(--turn-t) * 90deg))",
        "--turn-s": "calc(var(--turn-active, 0) * var(--turn-c1) * var(--turn-c1))",
        "--turn-u": `clamp(-1, calc(var(--turn-dy) / ${config.shiftRadius}), 1)`,
        "--turn-shift": `calc(-1 * var(--turn-active, 0) * ${config.shiftAmp} * sin(calc(var(--turn-u) * 90deg)))`,
        transform: "translateY(calc(var(--turn-shift, 0) * 1px))",
    } as CSSProperties;
}

function buildTickStyle(config: RailConfig): CSSProperties {
    const {min, max} = config.tickWidth;
    return {
        width: `${max}px`,
        height: `${config.tickHeight}px`,
        transform: `scaleX(calc((${min} + var(--turn-s, 0) * ${max - min}) / ${max})) rotate(calc(var(--turn-u, 0) * var(--turn-active, 0) * 11deg))`,
    } as CSSProperties;
}

function buildLabelStyle(config: RailConfig): CSSProperties {
    return {
        "--turn-lt": `clamp(0, calc((var(--turn-s, 0) - ${config.labelThreshold}) / ${1 - config.labelThreshold}), 1)`,
        opacity: "var(--turn-lt, 0)",
        transform: "translateX(calc((1 - var(--turn-lt, 0)) * 10px))",
    } as CSSProperties;
}

function nearestIndex(clientY: number, centerY: number, count: number, step: number): number {
    if (count <= 0) {
        return -1;
    }
    const mid = (count - 1) / 2;
    const raw = Math.round((clientY - centerY) / step + mid);
    return Math.max(0, Math.min(count - 1, raw));
}

export default function TurnRail({turns, viewportRef, onSelectTurn}: Props) {
    const compact = useCompact();
    const reducedMotion = usePrefersReducedMotion();
    const config = compact ? COMPACT_CONFIG : DESKTOP_CONFIG;

    const [activeTurnId, setActiveTurnId] = useState<string | null>(null);
    const [active, setActive] = useState(false);
    const [focusIndex, setFocusIndex] = useState(-1);

    const zoneRef = useRef<HTMLDivElement>(null);
    const triggerRef = useRef<HTMLDivElement>(null);
    const spinRef = useRef<HTMLDivElement>(null);
    const railRef = useRef<HTMLDivElement>(null);
    const centerRef = useRef(0);
    const activeRef = useRef(false);
    const draggingRef = useRef(false);
    const pointerIdRef = useRef<number | null>(null);
    const focusIndexRef = useRef(-1);
    const configRef = useRef(config);
    configRef.current = config;
    const onSelectRef = useRef(onSelectTurn);
    onSelectRef.current = onSelectTurn;

    const activeIndex = activeTurnId
        ? turns.findIndex(turn => turn.id === activeTurnId)
        : -1;
    const visibleEntries = useMemo(() => {
        if (turns.length <= config.maxEntries) {
            return turns;
        }
        const center = activeIndex >= 0 ? activeIndex : turns.length - 1;
        const start = Math.max(
            0,
            Math.min(
                turns.length - config.maxEntries,
                center - Math.floor(config.maxEntries / 2),
            ),
        );
        return turns.slice(start, start + config.maxEntries);
    }, [activeIndex, config.maxEntries, turns]);
    const entriesRef = useRef(visibleEntries);
    entriesRef.current = visibleEntries;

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

    const syncCenter = useCallback(() => {
        const rail = railRef.current;
        if (!rail) {
            return 0;
        }
        const rect = rail.getBoundingClientRect();
        const center = rect.top + rect.height / 2;
        centerRef.current = center;
        return center;
    }, []);

    useLayoutEffect(() => {
        syncCenter();
    }, [compact, config, syncCenter, visibleEntries.length]);

    const applyCursor = useCallback((clientY: number) => {
        const rail = railRef.current;
        const count = entriesRef.current.length;
        if (!rail || count === 0) {
            return;
        }
        const center = syncCenter();
        rail.style.setProperty("--turn-cursor", String(clientY - center));
        const currentConfig = configRef.current;
        const step = currentConfig.tickHeight + currentConfig.margin * 2;
        const next = nearestIndex(clientY, center, count, step);
        if (focusIndexRef.current !== next) {
            focusIndexRef.current = next;
            setFocusIndex(next);
        }
    }, [syncCenter]);

    const activate = useCallback((clientY: number) => {
        activeRef.current = true;
        setActive(true);
        const rail = railRef.current;
        if (rail) {
            rail.style.setProperty("--turn-active", "1");
        }
        applyCursor(clientY);
    }, [applyCursor]);

    const deactivate = useCallback(() => {
        activeRef.current = false;
        setActive(false);
        focusIndexRef.current = -1;
        setFocusIndex(-1);
        const rail = railRef.current;
        if (rail) {
            rail.style.setProperty("--turn-active", "0");
        }
    }, []);

    const ratchet = useCallback(() => {
        if (reducedMotion) {
            return;
        }
        const spinner = spinRef.current;
        if (!spinner) {
            return;
        }
        spinner.animate([
            {transform: "translateY(0) rotate(0deg)"},
            {transform: "translateY(1.5px) rotate(-1.4deg)"},
            {transform: "translateY(-2px) rotate(1deg)"},
            {transform: "translateY(1px) rotate(-0.5deg)"},
            {transform: "translateY(-0.5px) rotate(0.2deg)"},
            {transform: "translateY(0) rotate(0deg)"},
        ], {
            duration: 460,
            easing: "cubic-bezier(0.3, 0.75, 0.35, 1)",
        });
    }, [reducedMotion]);

    const selectIndex = useCallback((index: number) => {
        const entry = entriesRef.current[index];
        if (!entry) {
            return;
        }
        ratchet();
        onSelectRef.current(entry.id);
    }, [ratchet]);

    const handleTriggerEnter = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        if (draggingRef.current) {
            return;
        }
        activate(event.clientY);
    }, [activate]);

    const handleZoneMove = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        if (!activeRef.current) {
            return;
        }
        applyCursor(event.clientY);
    }, [applyCursor]);

    const handleZoneDown = useCallback((event: ReactPointerEvent<HTMLDivElement>) => {
        if (event.pointerType === "mouse" && event.button !== 0) {
            return;
        }
        event.preventDefault();
        draggingRef.current = true;
        pointerIdRef.current = event.pointerId;
        try {
            triggerRef.current?.setPointerCapture(event.pointerId);
        } catch {
            pointerIdRef.current = null;
        }
        activate(event.clientY);
    }, [activate]);

    const finishDrag = useCallback((select: boolean) => {
        if (!draggingRef.current) {
            return;
        }
        draggingRef.current = false;
        const pointerId = pointerIdRef.current;
        pointerIdRef.current = null;
        if (pointerId !== null) {
            try {
                triggerRef.current?.releasePointerCapture(pointerId);
            } catch {
                pointerIdRef.current = null;
            }
        }
        const index = focusIndexRef.current;
        deactivate();
        if (select && index >= 0) {
            selectIndex(index);
        }
    }, [deactivate, selectIndex]);

    const handleZoneUp = useCallback(() => {
        finishDrag(true);
    }, [finishDrag]);

    const handleZoneCancel = useCallback(() => {
        finishDrag(false);
    }, [finishDrag]);

    const handleZoneLeave = useCallback(() => {
        if (draggingRef.current) {
            return;
        }
        deactivate();
    }, [deactivate]);

    if (visibleEntries.length < 2) {
        return null;
    }

    const itemStyleMap = visibleEntries.map((entry, index) => ({
        entry,
        index,
        itemStyle: buildItemStyle(index, visibleEntries.length, config),
    }));
    const tickStyle = buildTickStyle(config);
    const labelStyle = buildLabelStyle(config);
    const railVars = buildRailVars(config);

    return (
        <div
            ref={zoneRef}
            className="turn-rail-zone absolute right-0 top-1/2 z-10 -translate-y-1/2 select-none"
            style={{
                paddingLeft: config.zonePadLeft,
                paddingRight: config.rightOffset,
                pointerEvents: active ? "auto" : "none",
            }}
            data-active={active ? "true" : "false"}
            onPointerMove={handleZoneMove}
            onPointerDown={handleZoneDown}
            onPointerUp={handleZoneUp}
            onPointerCancel={handleZoneCancel}
            onPointerLeave={handleZoneLeave}
        >
            <div
                ref={triggerRef}
                className="turn-rail-trigger flex touch-none items-center justify-end"
                style={{
                    pointerEvents: "auto",
                    paddingTop: config.triggerPadY,
                    paddingBottom: config.triggerPadY,
                    paddingLeft: config.triggerPadLeft,
                    touchAction: "none",
                }}
                onPointerEnter={handleTriggerEnter}
            >
                <div ref={spinRef} className="turn-rail-spin">
                    <div
                        ref={railRef}
                        className="turn-rail flex flex-col items-end"
                        role="group"
                        aria-label="切换对话轮次"
                        style={railVars}
                    >
                        {itemStyleMap.map(({entry, index, itemStyle}) => {
                            const focused = active && focusIndex === index;
                            const current = entry.id === activeTurnId;
                            const state = focused ? "focused" : current ? "visible" : "default";
                            return (
                                <button
                                    key={entry.id}
                                    type="button"
                                    data-turn-item="true"
                                    data-state={state}
                                    aria-label={`切换到第 ${index + 1} 轮：${entry.title}`}
                                    aria-current={current ? "true" : undefined}
                                    title={entry.title}
                                    className="turn-rail-item relative flex cursor-pointer items-center justify-end border-0 bg-transparent p-0"
                                    style={itemStyle}
                                    onClick={(event: ReactMouseEvent<HTMLButtonElement>) => {
                                        if (event.detail === 0) {
                                            selectIndex(index);
                                        }
                                    }}
                                >
                                    <span
                                        className="turn-rail-label pointer-events-none absolute right-full mr-3 whitespace-nowrap text-[13px] leading-none tracking-[0.005em]"
                                        style={labelStyle}
                                    >
                                        {truncateLabel(entry.title, config.railLabelMax)}
                                    </span>
                                    <span
                                        className="turn-rail-tick block shrink-0 rounded-full"
                                        style={tickStyle}
                                    />
                                </button>
                            );
                        })}
                    </div>
                </div>
            </div>
        </div>
    );
}
