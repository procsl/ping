import type { ButtonHTMLAttributes, ReactNode } from "react";

type ButtonVariant = "primary" | "secondary" | "ghost" | "danger";
type ButtonSize = "sm" | "md";

type ButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
    variant?: ButtonVariant;
    size?: ButtonSize;
};

const VARIANT_CLASS: Record<ButtonVariant, string> = {
    primary:
        "bg-[var(--contrast-bg)] text-[var(--contrast-fg)] hover:opacity-85 disabled:opacity-50",
    secondary:
        "border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg)] hover:bg-[var(--fill-soft)] disabled:opacity-50",
    ghost: "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] disabled:opacity-50",
    danger: "bg-[var(--danger-solid)] text-[var(--danger-solid-fg)] hover:bg-[var(--danger-solid-hover)] disabled:opacity-50",
};

const SIZE_CLASS: Record<ButtonSize, string> = {
    sm: "h-7 gap-1 rounded-[6px] px-2.5 text-[11px]",
    md: "h-10 gap-1.5 rounded-[8px] px-3.5 text-[13px] sm:h-8 sm:px-3 sm:text-[12px]",
};

export function buttonClassName(
    variant: ButtonVariant = "secondary",
    size: ButtonSize = "md",
): string {
    return `inline-flex shrink-0 items-center justify-center font-medium transition-[background-color,border-color,opacity,transform] duration-150 active:scale-[0.98] disabled:cursor-not-allowed disabled:active:scale-100 ${VARIANT_CLASS[variant]} ${SIZE_CLASS[size]}`;
}

export function Button({
    variant = "secondary",
    size = "md",
    type = "button",
    className = "",
    children,
    ...rest
}: ButtonProps) {
    return (
        <button
            type={type}
            className={`${buttonClassName(variant, size)} ${className}`}
            {...rest}
        >
            {children}
        </button>
    );
}

type IconButtonProps = ButtonHTMLAttributes<HTMLButtonElement> & {
    tone?: "default" | "danger";
    size?: "sm" | "md";
    bordered?: boolean;
    children: ReactNode;
};

export function iconButtonClassName(
    size: "sm" | "md" = "md",
    tone: "default" | "danger" = "default",
    bordered = false,
): string {
    const sizeClass =
        size === "sm"
            ? "h-7 w-7 rounded-[6px]"
            : "h-10 w-10 rounded-[8px] sm:h-8 sm:w-8";
    const toneClass =
        tone === "danger"
            ? "text-[var(--fg-faint)] hover:bg-[var(--fill-soft)] hover:text-[var(--danger-fg)]"
            : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]";
    return `inline-flex shrink-0 items-center justify-center transition-colors duration-150 active:scale-95 disabled:opacity-50 disabled:active:scale-100 ${sizeClass} ${toneClass} ${bordered ? "border border-[var(--border)] bg-[var(--bg-deep)]" : ""}`;
}

export function IconButton({
    tone = "default",
    size = "md",
    bordered = false,
    type = "button",
    className = "",
    children,
    ...rest
}: IconButtonProps) {
    return (
        <button
            type={type}
            className={`${iconButtonClassName(size, tone, bordered)} ${className}`}
            {...rest}
        >
            {children}
        </button>
    );
}
