import type { ReactNode } from "react";

export function Badge({
    children,
    title,
}: {
    children: ReactNode;
    title?: string;
}) {
    return (
        <span title={title} className="ui-badge">
            {children}
        </span>
    );
}

export function SectionTitle({
    title,
    hint,
}: {
    title: ReactNode;
    hint?: ReactNode;
}) {
    return (
        <div className="mb-2">
            <h3 className="text-[12px] font-medium text-[var(--fg)]">
                {title}
            </h3>
            {hint && (
                <div className="mt-1 text-[11px] leading-4 text-[var(--fg-muted)]">
                    {hint}
                </div>
            )}
        </div>
    );
}

export function EmptyHint({
    text,
    action,
}: {
    text: ReactNode;
    action?: ReactNode;
}) {
    return (
        <div className="flex flex-col items-center justify-center gap-2 rounded-[10px] border border-dashed border-[var(--border)] px-3 py-6 text-center text-[12px] text-[var(--fg-muted)]">
            <span>{text}</span>
            {action}
        </div>
    );
}

export function Switch({
    checked,
    onChange,
    ariaLabel,
    disabled = false,
    label,
}: {
    checked: boolean;
    onChange: () => void;
    ariaLabel: string;
    disabled?: boolean;
    label?: boolean;
}) {
    return (
        <div className="flex shrink-0 flex-col items-end gap-1">
            <button
                type="button"
                role="switch"
                aria-checked={checked}
                aria-label={ariaLabel}
                disabled={disabled}
                onClick={onChange}
                className={`relative h-6 w-11 shrink-0 rounded-full border transition-colors duration-150 disabled:opacity-50 ${
                    checked
                        ? "border-transparent bg-[var(--contrast-bg)]"
                        : "border-[var(--border)] bg-[var(--fill)]"
                }`}
            >
                <span
                    className={`absolute left-1 top-1 h-4 w-4 rounded-full bg-[var(--bg-surface)] shadow-sm transition-transform duration-150 ${
                        checked ? "translate-x-5" : "translate-x-0"
                    }`}
                />
            </button>
            {label && (
                <span className="text-[10px] text-[var(--fg-muted)]">
                    {checked ? "调用前确认" : "自动同意"}
                </span>
            )}
        </div>
    );
}
