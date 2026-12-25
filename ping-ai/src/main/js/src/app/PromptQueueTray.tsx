import {useState, useSyncExternalStore} from "react";
import {useAui} from "@assistant-ui/react";
import type {InboxItem, SessionManager} from "../sdk";
import {CloseIcon, UndoIcon} from "./icons";

type Props = {
    sdk: SessionManager;
    busy: boolean;
};

export default function PromptQueueTray({sdk, busy}: Props) {
    const aui = useAui();
    const inbox = useSyncExternalStore(sdk.subscribe, () => sdk.getSnapshot().inbox);
    const items = inbox.filter(item => item.delivery === "queue");
    const [dragOverId, setDragOverId] = useState<string | null>(null);
    const [draggingId, setDraggingId] = useState<string | null>(null);

    if (items.length === 0) {
        return null;
    }

    const reorderWith = (itemId: string, orderedIds: string[]) => {
        void sdk.inboxAction(itemId, "reorder", orderedIds).catch(() => undefined);
    };

    const moveByOffset = (index: number, offset: number) => {
        const target = index + offset;
        if (target < 0 || target >= items.length) {
            return;
        }
        const ids = items.map(item => item.id);
        const [moved] = ids.splice(index, 1);
        ids.splice(target, 0, moved);
        reorderWith(moved, ids);
    };

    const undoToComposer = async (item: InboxItem) => {
        try {
            await sdk.inboxAction(item.id, "undo");
            const current = aui.composer.getState().text;
            const next = current.trim() ? `${current}\n${item.text}` : item.text;
            aui.composer.setText(next);
            document.querySelector<HTMLElement>(".aui-lexical-input")?.focus();
        } catch {
            // 操作失败时队列由轮询恢复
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
                    {items.map((item, index) => {
                        const dragging = draggingId === item.id;
                        return (
                            <div
                                key={item.id}
                                role="listitem"
                                onDragOver={event => {
                                    event.preventDefault();
                                    event.dataTransfer.dropEffect = "move";
                                    if (dragOverId !== item.id) {
                                        setDragOverId(item.id);
                                    }
                                }}
                                onDragLeave={() => {
                                    if (dragOverId === item.id) {
                                        setDragOverId(null);
                                    }
                                }}
                                onDrop={event => {
                                    event.preventDefault();
                                    const sourceId = event.dataTransfer.getData("text/plain") || draggingId;
                                    setDragOverId(null);
                                    setDraggingId(null);
                                    if (!sourceId || sourceId === item.id) {
                                        return;
                                    }
                                    const ids = items.map(entry => entry.id).filter(id => id !== sourceId);
                                    ids.splice(index, 0, sourceId);
                                    reorderWith(sourceId, ids);
                                }}
                                className={`queue-row-item relative mb-[1px] flex h-8 items-center gap-2 rounded-[6px] pl-0.5 pr-1 transition-opacity ${
                                    dragging ? "opacity-40" : "opacity-100"
                                } ${dragOverId === item.id && draggingId !== item.id ? "bg-[var(--fill-soft)]" : ""}`}
                            >
                                <button
                                    type="button"
                                    draggable
                                    aria-label={`调整顺序 ${index + 1}`}
                                    title="拖动调整顺序（聚焦时可用 ↑/↓ 调整）"
                                    onDragStart={event => {
                                        event.dataTransfer.setData("text/plain", item.id);
                                        event.dataTransfer.effectAllowed = "move";
                                        setDraggingId(item.id);
                                    }}
                                    onDragEnd={() => {
                                        setDraggingId(null);
                                        setDragOverId(null);
                                    }}
                                    onKeyDown={event => {
                                        if (event.key === "ArrowUp") {
                                            event.preventDefault();
                                            moveByOffset(index, -1);
                                        } else if (event.key === "ArrowDown") {
                                            event.preventDefault();
                                            moveByOffset(index, 1);
                                        }
                                    }}
                                    className="flex h-[18.5px] w-[14px] shrink-0 cursor-grab items-center justify-center rounded-[3px] text-[var(--fg-faint)] outline-none transition-colors hover:text-[var(--fg-muted)] focus-visible:ring-1 focus-visible:ring-[var(--ring)]"
                                >
                                    <svg width="14" height="18.5" viewBox="0 0 14 18.5" aria-hidden="true" className="block">
                                        <rect x="4" y="4" width="2" height="2" fill="currentColor"/>
                                        <rect x="4" y="8.25" width="2" height="2" fill="currentColor"/>
                                        <rect x="4" y="12.5" width="2" height="2" fill="currentColor"/>
                                        <rect x="8" y="4" width="2" height="2" fill="currentColor"/>
                                        <rect x="8" y="8.25" width="2" height="2" fill="currentColor"/>
                                        <rect x="8" y="12.5" width="2" height="2" fill="currentColor"/>
                                    </svg>
                                </button>
                                <button
                                    type="button"
                                    onClick={() => void undoToComposer(item)}
                                    title={`${item.text}\n点击取回输入框编辑`}
                                    className="flex h-full min-w-0 flex-1 items-center gap-2 truncate text-left text-[14px] font-normal leading-5 text-[var(--fg)]"
                                >
                                    <span className="truncate">{item.text || item.attachments?.[0]?.name || "附件消息"}</span>
                                    {item.attachments && item.attachments.length > 0 && (
                                        <span className="shrink-0 text-[12px] text-[var(--fg-muted)]">
                                            {item.attachments.length} 个附件
                                        </span>
                                    )}
                                </button>
                                <div className="queue-row-actions flex shrink-0 items-center gap-0.5">
                                    <button
                                        type="button"
                                        onClick={() => {
                                            void sdk.inboxAction(item.id, "steer_now").catch(() => undefined);
                                        }}
                                        title={busy ? "立即引导到当前会话（发送但不中断当前工具）" : "立即发送这条消息"}
                                        className="h-[22px] rounded-[4px] px-1.5 text-[12px] font-medium leading-5 text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                                    >
                                        引导
                                    </button>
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
                                        onClick={() => {
                                            void sdk.inboxAction(item.id, "remove").catch(() => undefined);
                                        }}
                                        title="删除排队消息"
                                        className="flex h-6 w-6 items-center justify-center rounded-[4px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                                    >
                                        <CloseIcon className="h-4 w-4"/>
                                    </button>
                                </div>
                            </div>
                        );
                    })}
                </div>
            </div>
        </div>
    );
}
