import { useEffect, useRef, type ReactNode, type RefObject } from "react";
import { createPortal } from "react-dom";
import { CloseIcon } from "../icons";
import { IconButton } from "./Button";

const dialogStack: symbol[] = [];
let bodyLockCount = 0;
let savedBodyOverflow = "";

const FOCUSABLE =
    'button:not([disabled]), [href], input:not([disabled]), select:not([disabled]), textarea:not([disabled]), [tabindex]:not([tabindex="-1"])';

function isTop(id: symbol): boolean {
    return dialogStack[dialogStack.length - 1] === id;
}

type ShellProps = {
    open: boolean;
    onClose: () => void;
    role?: "dialog" | "alertdialog";
    ariaLabel?: string;
    labelledBy?: string;
    describedBy?: string;
    className: string;
    mobileSheet?: boolean;
    fullscreenOnMobile?: boolean;
    busy?: boolean;
    initialFocusRef?: RefObject<HTMLElement | null>;
    children: ReactNode;
};

export function ModalShell({
    open,
    onClose,
    role = "dialog",
    ariaLabel,
    labelledBy,
    describedBy,
    className,
    mobileSheet = true,
    fullscreenOnMobile = false,
    busy = false,
    initialFocusRef,
    children,
}: ShellProps) {
    const idRef = useRef(Symbol("dialog"));
    const panelRef = useRef<HTMLDivElement>(null);
    const previousFocusRef = useRef<Element | null>(null);
    const onCloseRef = useRef(onClose);
    onCloseRef.current = onClose;
    const busyRef = useRef(busy);
    busyRef.current = busy;

    useEffect(() => {
        if (!open) {
            return;
        }
        const id = idRef.current;
        previousFocusRef.current = document.activeElement;
        if (dialogStack.length === 0) {
            savedBodyOverflow = document.body.style.overflow;
            document.body.style.overflow = "hidden";
        }
        dialogStack.push(id);
        bodyLockCount += 1;

        const frame = window.requestAnimationFrame(() => {
            const target =
                initialFocusRef?.current ??
                panelRef.current?.querySelector<HTMLElement>(FOCUSABLE);
            (target ?? panelRef.current)?.focus({ preventScroll: true });
        });

        const handleKeyDown = (event: KeyboardEvent) => {
            if (!isTop(id)) {
                return;
            }
            if (event.key === "Escape") {
                if (event.defaultPrevented) {
                    return;
                }
                event.preventDefault();
                if (!busyRef.current) {
                    onCloseRef.current();
                }
                return;
            }
            if (event.key !== "Tab") {
                return;
            }
            const focusable =
                panelRef.current?.querySelectorAll<HTMLElement>(FOCUSABLE);
            if (!focusable || focusable.length === 0) {
                event.preventDefault();
                panelRef.current?.focus();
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
        document.addEventListener("keydown", handleKeyDown);
        return () => {
            window.cancelAnimationFrame(frame);
            document.removeEventListener("keydown", handleKeyDown);
            const index = dialogStack.indexOf(id);
            if (index >= 0) {
                dialogStack.splice(index, 1);
            }
            bodyLockCount = Math.max(0, bodyLockCount - 1);
            if (dialogStack.length === 0) {
                document.body.style.overflow = savedBodyOverflow;
            }
            const previous = previousFocusRef.current;
            if (
                previous instanceof HTMLElement &&
                document.contains(previous)
            ) {
                previous.focus({ preventScroll: true });
            }
        };
    }, [initialFocusRef, open]);

    if (!open) {
        return null;
    }

    const alignment = fullscreenOnMobile
        ? "items-stretch justify-center p-0 sm:items-center sm:p-4"
        : mobileSheet
            ? "items-end justify-center sm:items-center sm:p-4"
            : "items-center justify-center p-4";
    const surface = fullscreenOnMobile
        ? "border-0 sm:border sm:border-[var(--border)] rounded-none sm:rounded-[12px]"
        : mobileSheet
            ? "border border-[var(--border)] rounded-t-[14px] sm:rounded-[12px]"
            : "border border-[var(--border)] rounded-[12px]";

    return createPortal(
        <div
            className={`confirm-overlay fixed inset-0 z-50 flex bg-[var(--overlay-bg)] backdrop-blur-[2px] ${alignment}`}
            onClick={(event) => {
                if (
                    event.target === event.currentTarget &&
                    isTop(idRef.current) &&
                    !busy
                ) {
                    onCloseRef.current();
                }
            }}
        >
            <div
                ref={panelRef}
                role={role}
                tabIndex={-1}
                aria-modal="true"
                aria-label={ariaLabel}
                aria-labelledby={labelledBy}
                aria-describedby={describedBy}
                className={`confirm-dialog flex w-full flex-col overflow-hidden bg-[var(--bg-surface)] text-[var(--fg)] shadow-[var(--shadow)] outline-none ${surface} ${className}`}
            >
                {children}
            </div>
        </div>,
        document.body,
    );
}

type DialogProps = {
    open: boolean;
    title: ReactNode;
    subtitle?: ReactNode;
    icon?: ReactNode;
    ariaLabel: string;
    maxWidthClass?: string;
    heightClass?: string;
    mobileSheet?: boolean;
    busy?: boolean;
    initialFocusRef?: RefObject<HTMLElement | null>;
    subheader?: ReactNode;
    footer?: ReactNode;
    bodyClassName?: string;
    onClose: () => void;
    children: ReactNode;
};

export function Dialog({
    open,
    title,
    subtitle,
    icon,
    ariaLabel,
    maxWidthClass = "max-w-[560px]",
    heightClass = "max-h-[88vh] sm:max-h-[82vh]",
    mobileSheet = true,
    busy = false,
    initialFocusRef,
    subheader,
    footer,
    bodyClassName = "",
    onClose,
    children,
}: DialogProps) {
    return (
        <ModalShell
            open={open}
            onClose={onClose}
            ariaLabel={ariaLabel}
            className={`${maxWidthClass} ${heightClass}`}
            mobileSheet={mobileSheet}
            busy={busy}
            initialFocusRef={initialFocusRef}
        >
            <header className="flex shrink-0 items-center gap-2.5 border-b border-[var(--border)] px-4 py-3.5 sm:px-5">
                {icon && (
                    <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]">
                        {icon}
                    </span>
                )}
                <div className="min-w-0 flex-1">
                    <h2 className="truncate text-[14px] font-medium leading-5 text-[var(--fg)]">
                        {title}
                    </h2>
                    {subtitle && (
                        <div className="truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                            {subtitle}
                        </div>
                    )}
                </div>
                <IconButton
                    aria-label={`关闭${ariaLabel}`}
                    onClick={onClose}
                    disabled={busy}
                >
                    <CloseIcon className="h-4 w-4" />
                </IconButton>
            </header>
            {subheader && (
                <div className="shrink-0 border-b border-[var(--border)]">
                    {subheader}
                </div>
            )}
            <div
                className={`min-h-0 flex-1 overflow-y-auto px-4 py-4 sm:px-5 ${bodyClassName}`}
            >
                {children}
            </div>
            {footer && (
                <footer className="flex shrink-0 items-center justify-end gap-2 border-t border-[var(--border)] bg-[var(--bg-deep)] px-4 pb-[calc(0.75rem+env(safe-area-inset-bottom))] pt-3 sm:px-5 sm:pb-3">
                    {footer}
                </footer>
            )}
        </ModalShell>
    );
}
