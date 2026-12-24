import { useSyncExternalStore } from "react";
import { ComposerPrimitive } from "@assistant-ui/react";
import type { SessionManager } from "../sdk";
import { SendIcon, StopIcon } from "./icons";

type Props = {
    sdk: SessionManager;
};

export default function ChatComposer({sdk}: Props) {
    const running = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().running,
    );

    return (
        <div className="relative shrink-0 px-4 pb-[calc(env(safe-area-inset-bottom)+14px)] pt-2 md:px-8">
            <div className="mx-auto w-full max-w-3xl">
                <ComposerPrimitive.Root className="rounded-[22px] border border-stone-200/90 bg-white p-2 shadow-[0_8px_30px_rgba(28,25,23,0.07)] transition focus-within:border-stone-300 focus-within:shadow-[0_12px_38px_rgba(28,25,23,0.10)]">
                    <div className="flex items-end gap-2">
                        <ComposerPrimitive.Input
                            className="max-h-44 min-h-[42px] w-full resize-none bg-transparent px-3 py-2.5 text-[15px] leading-6 text-stone-900 outline-none placeholder:text-stone-400"
                            rows={1}
                            minRows={1}
                            maxRows={7}
                            submitOnEnter
                            cancelOnEscape
                            placeholder="给 Agent 发消息..."
                        />
                        {running ? (
                            <ComposerPrimitive.Cancel
                                className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-red-50 text-red-600 ring-1 ring-red-200 transition hover:bg-red-100 active:scale-95"
                                aria-label="停止生成"
                                title="停止生成"
                            >
                                <StopIcon className="h-4 w-4"/>
                            </ComposerPrimitive.Cancel>
                        ) : (
                            <ComposerPrimitive.Send
                                className="flex h-10 w-10 shrink-0 items-center justify-center rounded-2xl bg-zinc-900 text-white shadow-sm transition hover:bg-zinc-800 active:scale-95 disabled:opacity-35"
                                aria-label="发送消息"
                                title="发送消息"
                            >
                                <SendIcon className="h-4 w-4"/>
                            </ComposerPrimitive.Send>
                        )}
                    </div>
                </ComposerPrimitive.Root>
                <div className="mt-2 flex items-center justify-between gap-3 px-1 text-[10px] text-stone-400">
                    <span>Enter 发送 · Shift + Enter 换行</span>
                    <span className="inline-flex items-center gap-1.5">
                        <span className="h-1.5 w-1.5 rounded-full bg-emerald-500"/>
                        工具执行前会请求确认
                    </span>
                </div>
            </div>
        </div>
    );
}
