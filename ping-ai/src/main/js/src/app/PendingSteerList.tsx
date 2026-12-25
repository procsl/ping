import {useEffect, useState, useSyncExternalStore} from "react";
import type {SessionManager} from "../sdk";
import MessageAttachments from "./MessageAttachments";

export default function PendingSteerList({sdk}: {sdk: SessionManager}) {
    const inbox = useSyncExternalStore(sdk.subscribe, () => sdk.getSnapshot().inbox);
    const steers = inbox.filter(item => item.delivery === "steer");
    const [menuId, setMenuId] = useState<string | null>(null);

    useEffect(() => {
        if (!menuId) {
            return;
        }
        const close = (event: MouseEvent) => {
            const target = event.target as HTMLElement | null;
            if (!target?.closest("[data-pending-steer-menu]")) {
                setMenuId(null);
            }
        };
        document.addEventListener("mousedown", close);
        return () => document.removeEventListener("mousedown", close);
    }, [menuId]);

    useEffect(() => {
        if (menuId && !steers.some(item => item.id === menuId)) {
            setMenuId(null);
        }
    }, [menuId, steers]);

    if (steers.length === 0) {
        return null;
    }

    return (
        <div className="flex flex-col items-end gap-3 pt-4">
            {steers.map(item => (
                <div key={item.id} className="relative flex max-w-[90%] flex-col items-center sm:max-w-[80%]">
                    <button
                        type="button"
                        data-pending-steer-menu="trigger"
                        onClick={() => setMenuId(prev => prev === item.id ? null : item.id)}
                        title="待发送的引导消息 · 点击管理"
                        className="rounded-[12px] bg-[var(--fill)] px-4 py-2.5 text-left text-[14px] leading-[22px] text-[var(--fg)] transition-colors hover:bg-[var(--fill-soft)]"
                    >
                        {item.text && <span className="whitespace-pre-wrap break-words">{item.text}</span>}
                    </button>
                    {item.attachments && item.attachments.length > 0 && (
                        <div className="mt-1.5">
                            <MessageAttachments items={item.attachments}/>
                        </div>
                    )}
                    <span className="mt-2 select-none text-[12px] leading-4 text-[var(--fg-muted)]">待发送</span>
                    {menuId === item.id && (
                        <div
                            data-pending-steer-menu="menu"
                            role="menu"
                            className="absolute left-1/2 top-full z-30 mt-7 w-32 -translate-x-1/2 overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] py-1 shadow-[var(--shadow)]"
                        >
                            <button
                                type="button"
                                role="menuitem"
                                onClick={() => {
                                    setMenuId(null);
                                    void sdk.inboxAction(item.id, "to_queue").catch(() => undefined);
                                }}
                                className="block w-full px-3 py-1.5 text-left text-[13px] text-[var(--fg)] transition-colors hover:bg-[var(--fill-soft)]"
                            >
                                移至队列
                            </button>
                            <button
                                type="button"
                                role="menuitem"
                                onClick={() => {
                                    setMenuId(null);
                                    void sdk.inboxAction(item.id, "remove").catch(() => undefined);
                                }}
                                className="block w-full px-3 py-1.5 text-left text-[13px] text-[var(--danger-fg)] transition-colors hover:bg-[var(--fill-soft)]"
                            >
                                删除
                            </button>
                        </div>
                    )}
                </div>
            ))}
        </div>
    );
}
