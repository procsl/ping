import {useEffect, useMemo, useRef, useState} from "react";
import type {ReactNode} from "react";
import {CheckIcon, ChevronDownIcon, SearchIcon} from "./icons";

type Option = {
    value: string;
    label: string;
    hint?: string;
};

type Props = {
    value: string;
    options: Option[];
    onChange: (value: string) => void;
    ariaLabel: string;
    title?: string;
    buttonLabel?: string;
    icon?: ReactNode;
};

export default function PillSelect({
    value,
    options,
    onChange,
    ariaLabel,
    title,
    buttonLabel,
    icon,
}: Props) {
    const [open, setOpen] = useState(false);
    const [query, setQuery] = useState("");
    const rootRef = useRef<HTMLDivElement>(null);
    const searchable = options.length > 6;

    const selected = options.find(item => item.value === value);
    const label = buttonLabel ?? selected?.label ?? value;

    const filtered = useMemo(() => {
        const keyword = query.trim().toLowerCase();
        if (!keyword) {
            return options;
        }
        return options.filter(item =>
            item.label.toLowerCase().includes(keyword)
            || (item.hint?.toLowerCase().includes(keyword) ?? false));
    }, [options, query]);

    useEffect(() => {
        if (!open) {
            return;
        }
        const onPointerDown = (event: MouseEvent) => {
            if (!rootRef.current?.contains(event.target as Node)) {
                setOpen(false);
                setQuery("");
            }
        };
        const onKeyDown = (event: KeyboardEvent) => {
            if (event.key === "Escape") {
                event.stopPropagation();
                setOpen(false);
                setQuery("");
            }
        };
        document.addEventListener("mousedown", onPointerDown);
        document.addEventListener("keydown", onKeyDown);
        return () => {
            document.removeEventListener("mousedown", onPointerDown);
            document.removeEventListener("keydown", onKeyDown);
        };
    }, [open]);

    return (
        <div ref={rootRef} className="relative min-w-0">
            <button
                type="button"
                aria-label={ariaLabel}
                aria-haspopup="listbox"
                aria-expanded={open}
                title={title}
                onClick={() => {
                    setOpen(previous => !previous);
                    setQuery("");
                }}
                className={`inline-flex h-8 max-w-[200px] items-center gap-1 rounded-[6px] px-2 text-[12px] transition-colors sm:max-w-[240px] ${
                    open
                        ? "bg-[var(--fill-soft)] text-[var(--fg)]"
                        : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                }`}
            >
                {icon}
                <span className="truncate">{label}</span>
                <ChevronDownIcon className={`h-3 w-3 shrink-0 transition-transform ${open ? "rotate-180" : ""}`}/>
            </button>
            {open && (
                <div
                    role="listbox"
                    aria-label={ariaLabel}
                    className="animate-message-in absolute bottom-full left-0 z-50 mb-1.5 max-h-64 w-56 overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] shadow-[var(--shadow)] sm:w-64"
                >
                    {searchable && (
                        <div className="flex items-center gap-1.5 border-b border-[var(--border)] px-2.5 py-2 text-[var(--fg-muted)]">
                            <SearchIcon className="h-3 w-3 shrink-0"/>
                            <input
                                autoFocus
                                value={query}
                                onChange={event => setQuery(event.target.value)}
                                placeholder="搜索模型"
                                className="h-5 w-full bg-transparent text-[12px] text-[var(--fg)] outline-none placeholder:text-[var(--fg-faint)]"
                            />
                        </div>
                    )}
                    <div className="max-h-56 overflow-y-auto p-1">
                        {filtered.length === 0 ? (
                            <div className="px-2.5 py-3 text-center text-[11px] text-[var(--fg-muted)]">
                                没有匹配的选项
                            </div>
                        ) : filtered.map(item => {
                            const active = item.value === value;
                            return (
                                <button
                                    key={item.value || "__default__"}
                                    type="button"
                                    role="option"
                                    aria-selected={active}
                                    onClick={() => {
                                        onChange(item.value);
                                        setOpen(false);
                                        setQuery("");
                                    }}
                                    className={`flex w-full items-center gap-2 rounded-[6px] px-2.5 py-2 text-left transition-colors hover:bg-[var(--fill-soft)] ${
                                        active ? "text-[var(--fg)]" : "text-[var(--fg-muted)]"
                                    }`}
                                >
                                    <span className="min-w-0 flex-1">
                                        <span className={`block truncate text-[12px] leading-4 ${active ? "font-medium" : ""}`}>
                                            {item.label}
                                        </span>
                                        {item.hint && (
                                            <span className="mt-0.5 block truncate text-[10px] leading-4 text-[var(--fg-faint)]">
                                                {item.hint}
                                            </span>
                                        )}
                                    </span>
                                    {active && <CheckIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg)]"/>}
                                </button>
                            );
                        })}
                    </div>
                </div>
            )}
        </div>
    );
}
