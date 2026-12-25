import { useEffect, useId, useRef } from "react";
import type { ReactNode } from "react";
import { createPortal } from "react-dom";
import { AlertIcon } from "./icons";

type Props = {
    open: boolean;
    title: string;
    description: string;
    confirmLabel: string;
    cancelLabel?: string;
    tone?: "default" | "danger";
    icon?: ReactNode;
    onConfirm: () => void;
    onCancel: () => void;
};

export default function ConfirmDialog({
    open,
    title,
    description,
    confirmLabel,
    cancelLabel = "取消",
    tone = "default",
    icon,
    onConfirm,
    onCancel,
}: Props) {
    const titleId = useId();
    const descriptionId = useId();
    const dialogRef = useRef<HTMLDivElement>(null);
    const cancelRef = useRef<HTMLButtonElement>(null);
    const previousFocusRef = useRef<Element | null>(null);
    const onCancelRef = useRef(onCancel);
    onCancelRef.current = onCancel;

    useEffect(() => {
        if (!open) {
            return;
        }
        previousFocusRef.current = document.activeElement;
        const frame = window.requestAnimationFrame(() => {
            cancelRef.current?.focus({preventScroll: true});
        });
        const handleKeyDown = (event: KeyboardEvent) => {
            if (event.key === "Escape") {
                event.preventDefault();
                onCancelRef.current();
                return;
            }
            if (event.key !== "Tab") {
                return;
            }
            const focusable = dialogRef.current?.querySelectorAll<HTMLElement>(
                'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])',
            );
            if (!focusable || focusable.length === 0) {
                return;
            }
            const first = focusable[0];
            const last = focusable[focusable.length - 1];
            if (event.shiftKey && document.activeElement === first) {
                event.preventDefault();
                last.focus();
            } else if (!event.shiftKey && document.activeElement === last) {
                event.preventDefault();
                first.focus();
            }
        };
        document.addEventListener("keydown", handleKeyDown, true);
        return () => {
            window.cancelAnimationFrame(frame);
            document.removeEventListener("keydown", handleKeyDown, true);
            const previous = previousFocusRef.current;
            if (previous instanceof HTMLElement && document.contains(previous)) {
                previous.focus({preventScroll: true});
            }
        };
    }, [open]);

    if (!open) {
        return null;
    }

    const danger = tone === "danger";

    return createPortal(
        <div
            className="confirm-overlay fixed inset-0 z-50 flex items-center justify-center bg-[var(--overlay-bg)] p-4 backdrop-blur-[2px]"
            onClick={event => {
                if (event.target === event.currentTarget) {
                    onCancel();
                }
            }}
        >
            <div
                ref={dialogRef}
                role="alertdialog"
                aria-modal="true"
                aria-labelledby={titleId}
                aria-describedby={descriptionId}
                className="confirm-dialog w-full max-w-[360px] overflow-hidden rounded-[12px] border border-[var(--border)] bg-[var(--bg-surface)] shadow-[var(--shadow)]"
            >
                <div className="flex items-start gap-3 px-4 pb-4 pt-5 sm:px-5">
                    <span className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-[8px] border ${
                        danger
                            ? "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]"
                            : "border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg)]"
                    }`}>
                        {icon ?? <AlertIcon className="h-4 w-4"/>}
                    </span>
                    <div className="min-w-0 flex-1">
                        <h2
                            id={titleId}
                            className="text-[14px] font-medium leading-5 text-[var(--fg)]"
                        >
                            {title}
                        </h2>
                        <p
                            id={descriptionId}
                            className="mt-1.5 text-[12px] leading-[19px] text-[var(--fg-muted)]"
                        >
                            {description}
                        </p>
                    </div>
                </div>
                <div className="flex items-center justify-end gap-2 border-t border-[var(--border)] bg-[var(--bg-deep)] px-4 py-3 sm:px-5 sm:py-3.5">
                    <button
                        ref={cancelRef}
                        type="button"
                        onClick={onCancel}
                        className="inline-flex h-10 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-4 text-[13px] font-medium text-[var(--fg)] transition-colors duration-150 hover:bg-[var(--fill-soft)] active:scale-[0.99] sm:h-8 sm:text-[12px]"
                    >
                        {cancelLabel}
                    </button>
                    <button
                        type="button"
                        onClick={onConfirm}
                        className={`inline-flex h-10 items-center justify-center rounded-[8px] px-4 text-[13px] font-medium transition-colors duration-150 active:scale-[0.99] sm:h-8 sm:text-[12px] ${
                            danger
                                ? "bg-[var(--danger-solid)] text-white hover:bg-[var(--danger-solid-hover)]"
                                : "bg-[var(--contrast-bg)] text-[var(--contrast-fg)] hover:opacity-85"
                        }`}
                    >
                        {confirmLabel}
                    </button>
                </div>
            </div>
        </div>,
        document.body,
    );
}
