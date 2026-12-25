import { useMemo, useRef, useState } from "react";
import type { ReactNode } from "react";
import { CheckIcon, ChevronDownIcon } from "./icons";
import { Popover, SearchInput } from "./ui";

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

  const selected = options.find((item) => item.value === value);
  const label = buttonLabel ?? selected?.label ?? value;

  const filtered = useMemo(() => {
    const keyword = query.trim().toLowerCase();
    if (!keyword) {
      return options;
    }
    return options.filter(
      (item) =>
        item.label.toLowerCase().includes(keyword) ||
        (item.hint?.toLowerCase().includes(keyword) ?? false),
    );
  }, [options, query]);

  const close = () => {
    setOpen(false);
    setQuery("");
  };

  return (
    <div ref={rootRef} className="relative min-w-0">
      <button
        type="button"
        aria-label={ariaLabel}
        aria-haspopup="listbox"
        aria-expanded={open}
        title={title}
        onClick={() => {
          if (open) {
            close();
          } else {
            setOpen(true);
            setQuery("");
          }
        }}
        className={`inline-flex h-8 max-w-[200px] items-center gap-1 rounded-[6px] px-2 text-[12px] transition-colors sm:max-w-[240px] ${
          open
            ? "bg-[var(--fill-soft)] text-[var(--fg)]"
            : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
        }`}
      >
        {icon}
        <span className="truncate">{label}</span>
        <ChevronDownIcon
          className={`h-3 w-3 shrink-0 transition-transform ${open ? "rotate-180" : ""}`}
        />
      </button>
      <Popover
        open={open}
        onClose={close}
        anchorRef={rootRef}
        placement="top-start"
        minWidth={224}
        role="listbox"
        ariaLabel={ariaLabel}
        className="flex flex-col overflow-hidden"
        style={{ maxWidth: "calc(100vw - 16px)" }}
      >
        {searchable && (
          <div className="shrink-0 border-b border-[var(--border)] p-2">
            <SearchInput
              autoFocus
              bordered={false}
              value={query}
              onChange={(event) => setQuery(event.target.value)}
              onClear={() => setQuery("")}
              placeholder="搜索"
              className="h-7 px-1.5 sm:h-7"
            />
          </div>
        )}
        <div className="min-h-0 flex-1 overflow-y-auto p-1">
          {filtered.length === 0 ? (
            <div className="px-2.5 py-3 text-center text-[11px] text-[var(--fg-muted)]">
              没有匹配的选项
            </div>
          ) : (
            filtered.map((item) => {
              const active = item.value === value;
              return (
                <button
                  key={item.value || "__default__"}
                  type="button"
                  role="option"
                  aria-selected={active}
                  onClick={() => {
                    onChange(item.value);
                    close();
                  }}
                  className={`ui-menu-item ${active ? "bg-[var(--fill-soft)] font-medium" : ""}`}
                >
                  <span className="min-w-0 flex-1">
                    <span className="block truncate text-[12px] leading-4">
                      {item.label}
                    </span>
                    {item.hint && (
                      <span className="mt-0.5 block truncate text-[10px] font-normal leading-4 text-[var(--fg-faint)]">
                        {item.hint}
                      </span>
                    )}
                  </span>
                  {active && (
                    <CheckIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg)]" />
                  )}
                </button>
              );
            })
          )}
        </div>
      </Popover>
    </div>
  );
}
