import { useEffect, useMemo, useRef, useState } from "react";
import type { ProviderModelView } from "../sdk";
import { ChevronDownIcon, SearchIcon } from "./icons";
import { inputClassName, Popover } from "./ui";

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

export default function SearchableModelSelect({
    models,
    value,
    onChange,
}: Props) {
    const [open, setOpen] = useState(false);
    const [query, setQuery] = useState("");
    const [activeIndex, setActiveIndex] = useState(0);
    const rootRef = useRef<HTMLDivElement>(null);
    const listRef = useRef<HTMLDivElement>(null);

    const selected = models.find((model) => model.id === value);
    const display = open ? query : selected ? labelOf(selected) : value;

    const filtered = useMemo(() => {
        const keyword = query.trim().toLowerCase();
        if (!keyword) {
            return models;
        }
        return models.filter(
            (model) =>
                model.id.toLowerCase().includes(keyword) ||
                model.name.toLowerCase().includes(keyword),
        );
    }, [models, query]);

    useEffect(() => {
        setActiveIndex((index) => {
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
        const item = listRef.current?.querySelector<HTMLElement>(
            `[data-index="${activeIndex}"]`,
        );
        item?.scrollIntoView({ block: "nearest" });
    }, [activeIndex, open]);

    const openList = () => {
        if (open) {
            return;
        }
        setOpen(true);
        setQuery("");
        const index = models.findIndex((model) => model.id === value);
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
                setActiveIndex((index) => (index + 1) % filtered.length);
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
                setActiveIndex(
                    (index) => (index - 1 + filtered.length) % filtered.length,
                );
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
        if (event.key === "Tab") {
            closeList();
        }
    };

    return (
        <div ref={rootRef} className="relative">
            <SearchIcon className="pointer-events-none absolute left-3 top-1/2 z-10 h-3.5 w-3.5 -translate-y-1/2 text-[var(--fg-faint)]" />
            <input
                role="combobox"
                aria-expanded={open}
                aria-autocomplete="list"
                aria-label="搜索并选择模型"
                autoComplete="off"
                className={`${inputClassName} pl-9 pr-9`}
                value={display}
                placeholder={
                    models.length > 0 ? "输入关键字搜索模型" : "请先拉取模型"
                }
                onFocus={openList}
                onClick={() => {
                    if (!open) {
                        openList();
                    }
                }}
                onChange={(event) => {
                    setOpen(true);
                    setQuery(event.target.value);
                    setActiveIndex(0);
                }}
                onKeyDown={handleKeyDown}
            />
            <ChevronDownIcon
                className={`pointer-events-none absolute right-3 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-[var(--fg-faint)] transition-transform ${open ? "rotate-180" : ""}`}
            />
            <Popover
                open={open}
                onClose={closeList}
                anchorRef={rootRef}
                placement="bottom-start"
                matchAnchorWidth
                maxHeight={280}
                role="listbox"
                ariaLabel="模型列表"
                className="flex flex-col overflow-hidden"
            >
                <div
                    ref={listRef}
                    className="min-h-0 flex-1 overflow-y-auto p-1"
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
                                data-index={index}
                                data-highlighted={active ? "true" : "false"}
                                aria-selected={selectedItem}
                                onMouseDown={(event) => event.preventDefault()}
                                onMouseEnter={() => setActiveIndex(index)}
                                onClick={() => select(model)}
                                className="ui-menu-item flex-col items-stretch gap-0.5"
                            >
                                <span
                                    className={`truncate text-[12px] leading-4 ${selectedItem ? "font-medium" : ""}`}
                                >
                                    {model.name && model.name !== model.id
                                        ? model.name
                                        : model.id}
                                </span>
                                {model.name && model.name !== model.id && (
                                    <span className="truncate text-[10px] leading-4 text-[var(--fg-faint)]">
                                        {model.id}
                                    </span>
                                )}
                            </button>
                        );
                    })}
                </div>
            </Popover>
        </div>
    );
}
