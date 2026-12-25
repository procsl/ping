import { useEffect, useMemo, useRef, useState } from "react";
import type { ProviderModelView } from "../sdk";
import { ChevronDownIcon, SearchIcon } from "./icons";

type Props = {
    models: ProviderModelView[];
    value: string;
    onChange: (id: string) => void;
};

function labelOf(model: ProviderModelView): string {
    return model.name && model.name !== model.id
        ? `${model.name} · ${model.id}`
        : model.id;
}

export default function SearchableModelSelect({models, value, onChange}: Props) {
    const [open, setOpen] = useState(false);
    const [query, setQuery] = useState("");
    const [activeIndex, setActiveIndex] = useState(0);
    const rootRef = useRef<HTMLDivElement>(null);

    const selected = models.find(model => model.id === value);
    const display = open ? query : selected ? labelOf(selected) : value;

    const filtered = useMemo(() => {
        const keyword = query.trim().toLowerCase();
        if (!keyword) {
            return models;
        }
        return models.filter(model =>
            model.id.toLowerCase().includes(keyword)
            || model.name.toLowerCase().includes(keyword));
    }, [models, query]);

    useEffect(() => {
        setActiveIndex(index => {
            if (filtered.length === 0) {
                return 0;
            }
            return Math.min(index, filtered.length - 1);
        });
    }, [filtered]);

    useEffect(() => {
        if (!open) {
            return;
        }
        const handlePointerDown = (event: MouseEvent) => {
            if (!rootRef.current?.contains(event.target as Node)) {
                setOpen(false);
                setQuery("");
            }
        };
        document.addEventListener("mousedown", handlePointerDown);
        return () => document.removeEventListener("mousedown", handlePointerDown);
    }, [open]);

    const openList = () => {
        setOpen(true);
        setQuery("");
        const index = models.findIndex(model => model.id === value);
        setActiveIndex(Math.max(index, 0));
    };

    const closeList = () => {
        setOpen(false);
        setQuery("");
    };

    const select = (model: ProviderModelView) => {
        onChange(model.id);
        closeList();
    };

    const handleKeyDown = (event: React.KeyboardEvent<HTMLInputElement>) => {
        if (event.key === "ArrowDown") {
            event.preventDefault();
            if (!open) {
                openList();
                return;
            }
            if (filtered.length > 0) {
                setActiveIndex(index => (index + 1) % filtered.length);
            }
            return;
        }
        if (event.key === "ArrowUp") {
            event.preventDefault();
            if (!open) {
                openList();
                return;
            }
            if (filtered.length > 0) {
                setActiveIndex(index => (index - 1 + filtered.length) % filtered.length);
            }
            return;
        }
        if (event.key === "Enter") {
            if (open) {
                event.preventDefault();
                const target = filtered[activeIndex];
                if (target) {
                    select(target);
                }
            }
            return;
        }
        if (event.key === "Escape") {
            if (open) {
                event.preventDefault();
                event.stopPropagation();
                closeList();
            }
            return;
        }
        if (event.key === "Tab") {
            closeList();
        }
    };

    return (
        <div ref={rootRef} className="relative">
            <SearchIcon className="pointer-events-none absolute left-3 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--fg-faint)]"/>
            <input
                role="combobox"
                aria-expanded={open}
                aria-autocomplete="list"
                aria-label="搜索并选择模型"
                autoComplete="off"
                className="h-10 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] pl-9 pr-9 text-base text-[var(--fg)] outline-none transition-colors placeholder:text-[var(--fg-faint)] focus:border-[var(--ring)] sm:h-8 sm:text-[12px]"
                value={display}
                placeholder={models.length > 0 ? "输入关键字搜索模型" : "请先拉取模型列表"}
                onFocus={openList}
                onClick={() => {
                    if (!open) {
                        openList();
                    }
                }}
                onChange={event => {
                    setOpen(true);
                    setQuery(event.target.value);
                    setActiveIndex(0);
                }}
                onKeyDown={handleKeyDown}
            />
            <ChevronDownIcon className="pointer-events-none absolute right-3 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--fg-faint)]"/>
            {open && (
                <div
                    role="listbox"
                    className="absolute left-0 right-0 top-full z-30 mt-1.5 max-h-60 overflow-y-auto rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] p-1 shadow-[var(--shadow)]"
                >
                    {models.length === 0 && (
                        <div className="px-2.5 py-3 text-center text-[11px] text-[var(--fg-muted)]">
                            暂无模型，请先点击「拉取模型」
                        </div>
                    )}
                    {models.length > 0 && filtered.length === 0 && (
                        <div className="px-2.5 py-3 text-center text-[11px] text-[var(--fg-muted)]">
                            没有匹配的模型
                        </div>
                    )}
                    {filtered.map((model, index) => {
                        const active = index === activeIndex;
                        const selectedItem = model.id === value;
                        return (
                            <button
                                key={model.id}
                                type="button"
                                role="option"
                                aria-selected={selectedItem}
                                onMouseDown={event => event.preventDefault()}
                                onMouseEnter={() => setActiveIndex(index)}
                                onClick={() => select(model)}
                                className={`flex w-full flex-col rounded-[6px] px-2.5 py-2 text-left transition-colors ${
                                    active
                                        ? "bg-[var(--fill-soft)]"
                                        : "hover:bg-[var(--fill-soft)]"
                                }`}
                            >
                                <span className={`truncate text-[12px] leading-4 ${
                                    selectedItem
                                        ? "font-medium text-[var(--fg)]"
                                        : "text-[var(--fg)]"
                                }`}>
                                    {model.name && model.name !== model.id ? model.name : model.id}
                                </span>
                                {model.name && model.name !== model.id && (
                                    <span className="mt-0.5 truncate text-[10px] leading-4 text-[var(--fg-faint)]">
                                        {model.id}
                                    </span>
                                )}
                            </button>
                        );
                    })}
                </div>
            )}
        </div>
    );
}
