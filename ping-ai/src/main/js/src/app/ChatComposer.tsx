import { useSyncExternalStore } from "react";
import { ComposerPrimitive } from "@assistant-ui/react";
import type { SessionManager } from "../sdk";
import { SendIcon, SparklesIcon, StopIcon } from "./icons";

type Props = {
    sdk: SessionManager;
    agentName: string;
};

const MOBILE_QUERY = "(max-width: 767px)";

function useIsMobile(): boolean {
    return useSyncExternalStore(
        onChange => {
            const media = window.matchMedia(MOBILE_QUERY);
            media.addEventListener("change", onChange);
            return () => media.removeEventListener("change", onChange);
        },
        () => window.matchMedia(MOBILE_QUERY).matches,
        () => false,
    );
}

export default function ChatComposer({sdk, agentName}: Props) {
    const running = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().running,
    );
    const mobile = useIsMobile();

    return (
        <div className="relative shrink-0 px-4 pb-[calc(env(safe-area-inset-bottom)+14px)] pt-3 sm:px-6 md:pb-5 md:pt-0">
            <div className="mx-auto w-full max-w-[720px]">
                <ComposerPrimitive.Root className="flex min-h-[92px] flex-col justify-between rounded-[16px] border border-[var(--border)] bg-[var(--bg-deep)] px-4 pb-3 pt-3.5 transition-colors duration-150 focus-within:border-[#bdbdbd] md:min-h-[84px] md:rounded-[12px] md:px-4 md:pb-3 md:pt-3.5">
                    <ComposerPrimitive.Input
                        className="max-h-60 w-full resize-none bg-transparent text-base leading-[22px] text-[var(--fg)] outline-none placeholder:text-[var(--fg-muted)] sm:text-[14px] sm:leading-[20px]"
                        minRows={mobile ? 1 : 2}
                        maxRows={10}
                        submitOnEnter={!mobile}
                        cancelOnEscape
                        enterKeyHint={mobile ? "enter" : "send"}
                        autoComplete="off"
                        placeholder="给 Agent 发消息..."
                    />
                    <div className="mt-2.5 flex items-center justify-between gap-2 sm:mt-2">
                        <div className="inline-flex items-center gap-1.5 rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-2 py-1.5 text-[11px] text-[var(--fg-muted)] sm:rounded-[6px] sm:py-1">
                            <span className="flex h-4 w-4 items-center justify-center rounded-[4px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)]">
                                <SparklesIcon className="h-2.5 w-2.5"/>
                            </span>
                            {agentName}
                        </div>
                        <div className="ml-auto flex items-center gap-2">
                            {running ? (
                                <ComposerPrimitive.Cancel
                                    className="flex h-11 w-11 shrink-0 items-center justify-center rounded-[10px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)] transition-opacity duration-150 hover:opacity-80 active:scale-95 sm:h-8 sm:w-8 sm:rounded-[8px]"
                                    aria-label="停止生成"
                                    title="停止生成"
                                >
                                    <StopIcon className="h-4 w-4"/>
                                </ComposerPrimitive.Cancel>
                            ) : (
                                <ComposerPrimitive.Send
                                    className="flex h-11 w-11 shrink-0 items-center justify-center rounded-[10px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)] transition-opacity duration-150 hover:opacity-80 active:scale-95 disabled:opacity-35 sm:h-8 sm:w-8 sm:rounded-[8px]"
                                    aria-label="发送消息"
                                    title="发送消息"
                                >
                                    <SendIcon className="h-4 w-4"/>
                                </ComposerPrimitive.Send>
                            )}
                        </div>
                    </div>
                </ComposerPrimitive.Root>
                <div className="mt-2 hidden items-center justify-between gap-3 px-1 text-[11px] leading-4 text-[var(--fg-muted)] sm:flex">
                    <span>{mobile ? "回车换行 · 点击发送" : "Enter 发送 · Shift + Enter 换行"}</span>
                    <span className="inline-flex items-center gap-1.5">
                        <span className="h-1.5 w-1.5 rounded-full bg-[var(--fg-faint)]"/>
                        工具执行前会请求确认
                    </span>
                </div>
            </div>
        </div>
    );
}
