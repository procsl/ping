import type { InputHTMLAttributes } from "react";
import { CloseIcon, SearchIcon } from "../icons";

export const inputClassName =
    "h-10 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-3 text-base text-[var(--fg)] outline-none transition-colors placeholder:text-[var(--fg-faint)] focus:border-[var(--ring)] sm:h-8 sm:text-[12px]";
export const labelClassName =
    "mb-1.5 block text-[11px] font-medium text-[var(--fg-muted)]";

type SearchInputProps = InputHTMLAttributes<HTMLInputElement> & {
    onClear?: () => void;
    bordered?: boolean;
};

export function SearchInput({
    onClear,
    bordered = true,
    className = "",
    value,
    ...rest
}: SearchInputProps) {
    const hasValue =
        typeof value === "string" ? value.length > 0 : Boolean(value);
    return (
        <div
            className={`flex h-10 w-full items-center gap-2 rounded-[8px] border px-2.5 text-[var(--fg-muted)] transition-colors focus-within:border-[var(--ring)] sm:h-8 ${
                bordered
                    ? "border-[var(--border)] bg-[var(--bg-deep)]"
                    : "border-transparent"
            } ${className}`}
        >
            <SearchIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg-faint)]" />
            <input
                value={value}
                className="min-w-0 flex-1 bg-transparent text-base text-[var(--fg)] outline-none placeholder:text-[var(--fg-faint)] sm:text-[12px]"
                {...rest}
            />
            {hasValue && onClear && (
                <button
                    type="button"
                    aria-label="清空搜索"
                    onClick={onClear}
                    className="flex h-5 w-5 shrink-0 items-center justify-center rounded-[4px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                >
                    <CloseIcon className="h-3 w-3" />
                </button>
            )}
        </div>
    );
}
