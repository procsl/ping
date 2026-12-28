import {useState, useSyncExternalStore} from "react";
import {useAui} from "@assistant-ui/react";
import type {InboxItem, SessionManager} from "../sdk";
import {CloseIcon, UndoIcon} from "./icons";

type Props = {
    sdk: SessionManager;
    busy: boolean;
};

export default function PromptQueueTray({sdk}: Props) {
    const aui = useAui();
    const inbox = useSyncExternalStore(sdk.subscribe, () => sdk.getSnapshot().inbox);
    const items = inbox.filter(item => item.delivery === "queue");
    const [busyId, setBusyId] = useState<string | null>(null);

    if (items.length === 0) {
        return null;
    }

    const undoToComposer = async (item: InboxItem) => {
        if (busyId) return;
        setBusyId(item.id);
        try {
            await sdk.inboxAction(item.id, "undo");
            const current = aui.composer.getState().text;
            const next = current.trim() ? `${current}\n${item.text}` : item.text;
            aui.composer.setText(next);
            document.querySelector<HTMLElement>(".aui-lexical-input")?.focus();
        } catch {
        } finally {
            setBusyId(null);
        }
    };

    return (
        <div className="relative z-0 mb-[-12px] w-full" data-component="prompt-queue-tray">
            <div className="rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] px-1.5 pb-[20px] pt-1.5 shadow-sm">
                {items.length > 3 && (
                    <div className="px-2.5 pb-0.5 pt-1 text-[11px] font-medium tracking-[0.05em] text-[var(--fg-muted)]">
                        {items.length} 条排队消息
                    </div>
                )}
                <div className="no-scrollbar max-h-[148px] overflow-y-auto">
                    {items.map((item, index) => (
                        <div key={item.id} role="listitem"
                            className="queue-row-item relative mb-[1px] flex h-8 items-center gap-2 rounded-[6px] pl-1.5 pr-1">
                            <button
                                type="button"
                                onClick={() => void undoToComposer(item)}
                                title={`${item.text}\n点击取回输入框编辑`}
                                className="flex h-full min-w-0 flex-1 items-center gap-2 truncate text-left text-[14px] font-normal leading-5 text-[var(--fg)]"
                            >
                                <span className="truncate">{item.text || "附件消息"}</span>
                            </button>
                            <div className="queue-row-actions flex shrink-0 items-center gap-0.5">
                                <button
                                    type="button"
                                    aria-label={`撤回排队消息 ${index + 1}`}
                                    onClick={() => void undoToComposer(item)}
                                    title="撤回排队的提示词（取回输入框编辑）"
                                    className="flex h-6 w-6 items-center justify-center rounded-[4px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                                >
                                    <UndoIcon className="h-4 w-4"/>
                                </button>
                                <button
                                    type="button"
                                    aria-label={`删除排队消息 ${index + 1}`}
                                    onClick={() => void sdk.inboxAction(item.id, "remove").catch(() => undefined)}
                                    title="删除排队消息"
                                    className="flex h-6 w-6 items-center justify-center rounded-[4px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                                >
                                    <CloseIcon className="h-4 w-4"/>
                                </button>
                            </div>
                        </div>
                    ))}
                </div>
            </div>
        </div>
    );
}
