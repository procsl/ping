import type { ReactNode } from "react";
import { AlertIcon, CheckIcon } from "../icons";
import { Button, inputClassName, labelClassName } from "../ui";

export const SETTINGS_INPUT_CLASS = `${inputClassName} h-9 sm:h-8`;
export const SETTINGS_LABEL_CLASS = labelClassName;

export function SettingsError({message, onDismiss}: {message: string; onDismiss?: () => void}) {
    if (!message) {
        return null;
    }
    return (
        <div role="alert" className="flex items-start gap-2 rounded-[8px] border border-[var(--danger-border)] bg-[var(--danger-bg)] px-3 py-2.5 text-[12px] leading-5 text-[var(--danger-fg)]">
            <AlertIcon className="mt-0.5 h-3.5 w-3.5 shrink-0"/>
            <span className="min-w-0 flex-1 break-words">{message}</span>
            {onDismiss && (
                <button type="button" onClick={onDismiss} className="shrink-0 text-[11px] underline-offset-2 hover:underline">
                    关闭
                </button>
            )}
        </div>
    );
}

export function SettingsNotice({message, tone = "neutral"}: {
    message: ReactNode;
    tone?: "neutral" | "success" | "warning";
}) {
    const toneClass = tone === "success"
        ? "border-[var(--success-border)] bg-[var(--success-bg)] text-[var(--success-fg)]"
        : tone === "warning"
            ? "border-[var(--warning-border)] bg-[var(--warning-bg)] text-[var(--warning-fg)]"
            : "border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]";
    return (
        <div className={`flex items-start gap-2 rounded-[8px] border px-3 py-2.5 text-[11px] leading-4 ${toneClass}`}>
            {tone === "success" && <CheckIcon className="mt-0.5 h-3.5 w-3.5 shrink-0"/>}
            <span className="min-w-0 flex-1">{message}</span>
        </div>
    );
}

export function SettingsHeader({title, description, actions, back}: {
    title: string;
    description?: ReactNode;
    actions?: ReactNode;
    back?: ReactNode;
}) {
    return (
        <div className={`${actions ? "flex" : "hidden md:flex"} mb-3 flex-wrap items-start justify-between gap-3 md:mb-4`}>
            <div className="hidden min-w-0 flex-1 md:block">
                {back}
                <h3 className="text-[15px] font-semibold leading-5 tracking-tight text-[var(--fg)]">{title}</h3>
                {description && (
                    <p className="mt-1 max-w-[560px] text-[11px] leading-4 text-[var(--fg-muted)]">{description}</p>
                )}
            </div>
            {actions && <div className="flex shrink-0 items-center gap-2">{actions}</div>}
        </div>
    );
}

export function SettingsCard({children, className = ""}: {children: ReactNode; className?: string}) {
    return (
        <div className={`overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] ${className}`}>
            {children}
        </div>
    );
}

export function SettingsGroup({title, description, children, action}: {
    title?: string;
    description?: ReactNode;
    children: ReactNode;
    action?: ReactNode;
}) {
    return (
        <section className="space-y-2">
            {(title || action) && (
                <div className="flex items-end justify-between gap-2">
                    <div>
                        {title && <h4 className="text-[11px] font-medium text-[var(--fg-muted)]">{title}</h4>}
                        {description && <p className="mt-0.5 text-[11px] leading-4 text-[var(--fg-faint)]">{description}</p>}
                    </div>
                    {action}
                </div>
            )}
            {children}
        </section>
    );
}

export function SettingsRow({title, description, meta, children, className = ""}: {
    title?: ReactNode;
    description?: ReactNode;
    meta?: ReactNode;
    children?: ReactNode;
    className?: string;
}) {
    return (
        <div className={`flex min-w-0 items-start gap-3 px-3.5 py-3 ${className}`}>
            {(title || description) && (
                <div className="min-w-0 flex-1">
                    {title && (
                        <div className="flex flex-wrap items-center gap-1.5 text-[12px] font-medium leading-5 text-[var(--fg)]">
                            {title}
                            {meta}
                        </div>
                    )}
                    {description && (
                        <div className="mt-0.5 break-words text-[11px] leading-4 text-[var(--fg-muted)]">
                            {description}
                        </div>
                    )}
                </div>
            )}
            {children && <div className="flex w-full min-w-0 items-center gap-2 sm:w-auto sm:shrink-0">{children}</div>}
        </div>
    );
}

export function SettingsField({label, hint, children, className = ""}: {
    label: string;
    hint?: ReactNode;
    children: ReactNode;
    className?: string;
}) {
    return (
        <label className={`block ${className}`}>
            <span className={SETTINGS_LABEL_CLASS}>{label}</span>
            {children}
            {hint && <span className="mt-1.5 block text-[10px] leading-4 text-[var(--fg-muted)]">{hint}</span>}
        </label>
    );
}

export function SettingsEmpty({text, action}: {text: ReactNode; action?: ReactNode}) {
    return (
        <div className="flex flex-col items-center justify-center gap-3 rounded-[10px] border border-dashed border-[var(--border)] bg-[var(--bg-deep)] px-4 py-8 text-center text-[12px] text-[var(--fg-muted)]">
            <span>{text}</span>
            {action}
        </div>
    );
}

export function SettingsTag({children, tone = "default"}: {
    children: ReactNode;
    tone?: "default" | "accent" | "muted" | "danger";
}) {
    const className = tone === "accent"
        ? "border-transparent bg-[var(--contrast-bg)] text-[var(--contrast-fg)]"
        : tone === "danger"
            ? "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]"
            : tone === "muted"
                ? "border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-faint)]"
                : "border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]";
    return (
        <span className={`inline-flex shrink-0 items-center rounded-[4px] border px-1.5 py-0.5 text-[10px] leading-3 ${className}`}>
            {children}
        </span>
    );
}

export function SettingsSaveBar({dirty, saving, onSave, onReset, saveLabel = "保存更改", resetLabel = "取消", extra}: {
    dirty: boolean;
    saving: boolean;
    onSave: () => void;
    onReset?: () => void;
    saveLabel?: string;
    resetLabel?: string;
    extra?: ReactNode;
}) {
    if (!dirty && !extra) {
        return null;
    }
    return (
        <div className="sticky bottom-0 z-10 -mx-4 mt-4 flex flex-wrap items-center justify-between gap-3 border-t border-[var(--border)] bg-[var(--bg-surface)] px-4 pb-[calc(0.75rem+env(safe-area-inset-bottom))] pt-3 sm:mx-0 sm:rounded-[10px] sm:border sm:px-3.5 sm:pb-3">
            <div className="min-w-0 flex-1 text-[11px] text-[var(--fg-muted)]">
                {extra ?? (dirty ? "有尚未保存的更改" : "")}
            </div>
            <div className="flex shrink-0 items-center gap-2">
                {onReset && (
                    <Button variant="secondary" size="sm" disabled={saving} onClick={onReset}>
                        {resetLabel}
                    </Button>
                )}
                <Button variant="primary" size="sm" disabled={saving || !dirty} onClick={onSave}>
                    {saving ? "保存中..." : saveLabel}
                </Button>
            </div>
        </div>
    );
}

export function SettingsList({children}: {children: ReactNode}) {
    return (
        <div className="divide-y divide-[var(--border)]">
            {children}
        </div>
    );
}
