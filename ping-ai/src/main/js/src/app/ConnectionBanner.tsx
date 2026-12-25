import {useEffect, useRef, useState, useSyncExternalStore} from "react";
import type {SessionManager} from "../sdk";
import {CheckIcon} from "./icons";

type Props = {
    sdk: SessionManager;
};

export default function ConnectionBanner({sdk}: Props) {
    const channelState = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().channelState,
    );
    const reconnecting = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().reconnecting,
    );
    const attempt = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().reconnectAttempt,
    );
    const canResume = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().canResume,
    );
    const active = channelState !== "connected" || reconnecting || canResume;
    const [justResumed, setJustResumed] = useState(false);
    const prevActiveRef = useRef(active);

    useEffect(() => {
        if (prevActiveRef.current && !active && channelState === "connected") {
            setJustResumed(true);
        }
        prevActiveRef.current = active;
    }, [active, channelState]);

    useEffect(() => {
        if (!justResumed) {
            return;
        }
        const timer = window.setTimeout(() => setJustResumed(false), 2000);
        return () => window.clearTimeout(timer);
    }, [justResumed]);

    if (!active) {
        return justResumed ? (
            <div className="shrink-0 px-4 pb-1.5 sm:px-6 sm:pb-1" aria-live="polite">
                <div className="mx-auto flex w-full max-w-[720px]">
                    <div className="animate-message-in inline-flex items-center gap-1.5 rounded-full border border-[var(--success-border)] bg-[var(--success-bg)] px-2.5 py-1 text-[11px] font-medium text-[var(--success-fg)]">
                        <CheckIcon className="h-3 w-3"/>
                        连接已恢复
                    </div>
                </div>
            </div>
        ) : null;
    }

    let title: string;
    if (channelState === "offline") {
        title = "网络已断开，等待网络恢复";
    } else if (channelState === "closed") {
        title = "连接已停止，未在自动重连";
    } else if (channelState === "connected" && reconnecting) {
        title = "连接已恢复，正在同步会话消息";
    } else if (channelState === "connected" && canResume) {
        title = "回复同步已暂停，可手动继续恢复";
    } else {
        title = attempt > 1 ? `正在重新连接（第 ${attempt} 次尝试）` : "连接已断开，正在重新连接";
    }

    return (
        <div className="shrink-0 px-4 pb-1.5 sm:px-6 sm:pb-1" aria-live="polite">
            <div className="mx-auto w-full max-w-[720px]">
                <div
                    role="status"
                    className="animate-message-in flex items-center gap-2.5 rounded-[10px] border border-[var(--warning-border)] bg-[var(--warning-bg)] px-3.5 py-2 text-[12px] leading-5 text-[var(--warning-fg)] sm:rounded-[8px] sm:px-3 sm:py-1.5"
                >
                    {channelState === "closed" || channelState === "offline" ? (
                        <span className="h-2 w-2 shrink-0 rounded-full bg-[var(--warning)]"/>
                    ) : (
                        <span className="h-3 w-3 shrink-0 animate-spin rounded-full border-2 border-[var(--warning-border)] border-t-[var(--warning-fg)]"/>
                    )}
                    <div className="min-w-0 flex-1">
                        <div className="font-medium">{title}</div>
                        <div className="text-[11px] leading-4 text-[var(--warning-fg)]">
                            服务端回合会继续执行，重连后将从断点恢复，不会重复发送。
                        </div>
                    </div>
                    {canResume && channelState === "connected" && (
                        <button
                            type="button"
                            onClick={() => void sdk.resumeRun()}
                            className="inline-flex h-8 shrink-0 items-center justify-center rounded-[6px] border border-[var(--warning-border)] bg-[var(--bg-surface)] px-2.5 text-[11px] font-medium text-[var(--warning-fg)] transition-colors hover:bg-[var(--warning-bg-strong)] active:scale-95"
                        >
                            继续同步回复
                        </button>
                    )}
                    <button
                        type="button"
                        onClick={() => void sdk.retryConnection()}
                        className="inline-flex h-8 shrink-0 items-center justify-center rounded-[6px] border border-[var(--warning-border)] bg-[var(--bg-surface)] px-2.5 text-[11px] font-medium text-[var(--warning-fg)] transition-colors hover:bg-[var(--warning-bg-strong)] active:scale-95"
                    >
                        立即重连
                    </button>
                </div>
            </div>
        </div>
    );
}
