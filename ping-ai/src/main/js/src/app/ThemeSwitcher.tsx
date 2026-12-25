import {useEffect, useRef, useState} from "react";
import {useTheme} from "next-themes";
import {CheckIcon, MonitorIcon, MoonIcon, SunIcon} from "./icons";
import {usePalette} from "./theme/ThemeProvider";
import {PALETTES} from "./theme/palettes";

const MODES = [
    {value: "light", label: "浅色", icon: <SunIcon className="h-3.5 w-3.5"/>},
    {value: "dark", label: "深色", icon: <MoonIcon className="h-3.5 w-3.5"/>},
    {value: "system", label: "跟随系统", icon: <MonitorIcon className="h-3.5 w-3.5"/>},
] as const;

export default function ThemeSwitcher() {
    const {theme, setTheme, resolvedTheme} = useTheme();
    const {palette, setPalette} = usePalette();
    const [open, setOpen] = useState(false);
    const rootRef = useRef<HTMLDivElement>(null);

    useEffect(() => {
        if (!open) {
            return;
        }
        const onPointerDown = (event: MouseEvent) => {
            if (!rootRef.current?.contains(event.target as Node)) {
                setOpen(false);
            }
        };
        const onKeyDown = (event: KeyboardEvent) => {
            if (event.key === "Escape") {
                setOpen(false);
            }
        };
        document.addEventListener("mousedown", onPointerDown);
        document.addEventListener("keydown", onKeyDown);
        return () => {
            document.removeEventListener("mousedown", onPointerDown);
            document.removeEventListener("keydown", onKeyDown);
        };
    }, [open]);

    const currentMode = theme ?? "system";

    return (
        <div ref={rootRef} className="relative">
            <button
                type="button"
                aria-label="切换主题"
                aria-haspopup="dialog"
                aria-expanded={open}
                title="切换主题"
                onClick={() => setOpen(previous => !previous)}
                className="relative flex h-9 w-9 items-center justify-center overflow-hidden rounded-[6px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95"
            >
                <span className="inline-flex transition-transform duration-200 dark:-rotate-90 dark:scale-0">
                    <SunIcon className="h-4 w-4"/>
                </span>
                <span className="absolute inline-flex rotate-90 scale-0 transition-transform duration-200 dark:rotate-0 dark:scale-100">
                    <MoonIcon className="h-4 w-4"/>
                </span>
            </button>
            {open && (
                <div
                    role="dialog"
                    aria-label="主题设置"
                    className="animate-message-in absolute right-0 top-full z-50 mt-2 w-64 rounded-[12px] border border-[var(--border)] bg-[var(--bg-surface)] p-3 shadow-[var(--shadow)]"
                >
                    <div className="mb-2 text-[11px] font-medium text-[var(--fg-muted)]">
                        明暗模式
                    </div>
                    <div className="grid grid-cols-3 gap-1 rounded-[8px] bg-[var(--fill-soft)] p-1">
                        {MODES.map(item => {
                            const active = currentMode === item.value;
                            return (
                                <button
                                    key={item.value}
                                    type="button"
                                    aria-pressed={active}
                                    onClick={() => setTheme(item.value)}
                                    className={`flex flex-col items-center justify-center gap-1 rounded-[6px] py-1.5 text-[11px] transition-colors ${
                                        active
                                            ? "bg-[var(--bg-surface)] font-medium text-[var(--fg)] shadow-sm"
                                            : "text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                    }`}
                                >
                                    {item.icon}
                                    <span>{item.label}</span>
                                </button>
                            );
                        })}
                    </div>

                    <div className="mb-1.5 mt-3.5 flex items-center justify-between text-[11px] font-medium text-[var(--fg-muted)]">
                        <span>配色主题</span>
                        {resolvedTheme === "dark" && <span className="text-[10px] font-normal">深色适配中</span>}
                    </div>
                    <div className="space-y-0.5">
                        {PALETTES.map(item => {
                            const active = palette === item.id;
                            return (
                                <button
                                    key={item.id}
                                    type="button"
                                    role="radio"
                                    aria-checked={active}
                                    onClick={() => setPalette(item.id)}
                                    className={`flex w-full items-center gap-2.5 rounded-[8px] px-2 py-2 text-left transition-colors ${
                                        active
                                            ? "bg-[var(--fill-soft)] text-[var(--fg)]"
                                            : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                                    }`}
                                >
                                    <span className="flex items-center -space-x-1">
                                        {item.swatches.map(color => (
                                            <span
                                                key={color}
                                                className="h-3.5 w-3.5 rounded-full border border-[var(--border)]"
                                                style={{backgroundColor: color}}
                                            />
                                        ))}
                                    </span>
                                    <span className="flex-1 text-[12px] font-medium">{item.label}</span>
                                    {active && <CheckIcon className="h-3.5 w-3.5 text-[var(--accent)]"/>}
                                </button>
                            );
                        })}
                    </div>
                </div>
            )}
        </div>
    );
}
