import { useId } from "react";
import type { ReactNode } from "react";
import { AlertIcon } from "./icons";
import { Button, ModalShell } from "./ui";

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
    const danger = tone === "danger";

    return (
        <ModalShell
            open={open}
            onClose={onCancel}
            role="alertdialog"
            labelledBy={titleId}
            describedBy={descriptionId}
            className="max-w-[360px]"
            mobileSheet={false}
        >
            <div className="flex items-start gap-3 px-4 pb-4 pt-5 sm:px-5">
                <span
                    className={`flex h-9 w-9 shrink-0 items-center justify-center rounded-[8px] border ${
                        danger
                            ? "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]"
                            : "border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg)]"
                    }`}
                >
                    {icon ?? <AlertIcon className="h-4 w-4" />}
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
                <Button variant="secondary" onClick={onCancel}>
                    {cancelLabel}
                </Button>
                <Button
                    variant={danger ? "danger" : "primary"}
                    onClick={onConfirm}
                >
                    {confirmLabel}
                </Button>
            </div>
        </ModalShell>
    );
}
