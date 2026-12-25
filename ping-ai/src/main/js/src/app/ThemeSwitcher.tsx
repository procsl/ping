import { useRef, useState } from "react";
import { useTheme } from "next-themes";
import { CheckIcon, MonitorIcon, MoonIcon, SunIcon } from "./icons";
import { usePalette } from "./theme/ThemeProvider";
import { PALETTES } from "./theme/palettes";
import { IconButton, Popover } from "./ui";

const MODES = [
    {
        value: "light",
        label: "浅色",
        icon: <SunIcon className="h-3.5 w-3.5" />,
    },
    {
        value: "dark",
        label: "深色",
        icon: <MoonIcon className="h-3.5 w-3.5" />,
    },
    {
        value: "system",
        label: "跟随系统",
        icon: <MonitorIcon className="h-3.5 w-3.5" />,
    },
] as const;

export default function ThemeSwitcher() {
    const { theme, setTheme } = useTheme();
    const { palette, setPalette } = usePalette();
    const [open, setOpen] = useState(false);
    const rootRef = useRef<HTMLDivElement>(null);

    const currentMode = theme ?? "system";

    return (
        <div ref={rootRef} className="relative">
            <IconButton
                aria-label="切换主题"
                title="切换主题"
                aria-haspopup="dialog"
                aria-expanded={open}
                onClick={() => setOpen((previous) => !previous)}
                className="relative overflow-hidden"
            >
                <span className="inline-flex transition-transform duration-200 dark:-rotate-90 dark:scale-0">
                    <SunIcon className="h-4 w-4" />
                </span>
                <span className="absolute inline-flex rotate-90 scale-0 transition-transform duration-200 dark:rotate-0 dark:scale-100">
                    <MoonIcon className="h-4 w-4" />
                </span>
            </IconButton>
            <Popover
                open={open}
                onClose={() => setOpen(false)}
                anchorRef={rootRef}
                placement="bottom-end"
                minWidth={256}
                role="dialog"
                ariaLabel="主题设置"
                className="w-64 p-3"
            >
                <div className="mb-2 text-[11px] font-medium text-[var(--fg-muted)]">
                    明暗模式
                </div>
                <div className="grid grid-cols-3 gap-1 rounded-[8px] bg-[var(--fill-soft)] p-1">
                    {MODES.map((item) => {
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
                </div>
                <div className="space-y-0.5">
                    {PALETTES.map((item) => {
                        const active = palette === item.id;
                        return (
                            <button
                                key={item.id}
                                type="button"
                                role="radio"
                                aria-checked={active}
                                onClick={() => setPalette(item.id)}
                                className={`ui-menu-item gap-2.5 px-2 ${
                                    active
                                        ? "bg-[var(--fill-soft)] font-medium"
                                        : "text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                }`}
                            >
                                <span className="flex items-center -space-x-1">
                                    {item.swatches.map((color) => (
                                        <span
                                            key={color}
                                            className="h-3.5 w-3.5 rounded-full border border-[var(--border)]"
                                            style={{ backgroundColor: color }}
                                        />
                                    ))}
                                </span>
                                <span className="flex-1 text-[12px]">
                                    {item.label}
                                </span>
                                {active && (
                                    <CheckIcon className="h-3.5 w-3.5 text-[var(--accent)]" />
                                )}
                            </button>
                        );
                    })}
                </div>
            </Popover>
        </div>
    );
}
