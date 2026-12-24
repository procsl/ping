import { useState, useSyncExternalStore } from "react";
import {
    ComposerPrimitive,
    MessagePrimitive,
    ThreadPrimitive,
    useMessage,
} from "@assistant-ui/react";
import MarkdownText from "./MarkdownText";
import type { ChatStore, PendingApproval } from "../transport/channelTransport";

type Props = {
    store: ChatStore;
    error: string;
    onDismissError: () => void;
};

export default function ChatThread({store, error, onDismissError}: Props) {
    const snapshot = useSyncExternalStore(store.subscribe, store.getSnapshot);

    return (
        <ThreadPrimitive.Root className="relative flex min-h-0 flex-1 flex-col bg-[#fafafa]">
            <ThreadPrimitive.Viewport className="min-h-0 flex-1 overflow-y-auto">
                <div className="mx-auto flex min-h-full w-full max-w-3xl flex-col px-3 py-4 md:px-6 md:py-6">
                    <ThreadPrimitive.Empty>
                        <EmptyState/>
                    </ThreadPrimitive.Empty>

                    <ThreadPrimitive.Messages
                        components={{
                            UserMessage,
                            AssistantMessage: () => <AssistantMessage store={store}/>,
                        }}
                    />

                    {snapshot.pendingApproval && (
                        <ApprovalCard store={store} approval={snapshot.pendingApproval}/>
                    )}

                    {error && (
                        <div className="my-3 flex items-start gap-2 rounded-xl border border-red-200 bg-red-50 px-3 py-2 text-sm text-red-700">
                            <span className="min-w-0 flex-1 break-words">{error}</span>
                            <button
                                type="button"
                                aria-label="关闭错误"
                                className="shrink-0 text-red-400 active:text-red-600"
                                onClick={onDismissError}
                            >
                                ×
                            </button>
                        </div>
                    )}
                </div>
            </ThreadPrimitive.Viewport>

            <ThreadPrimitive.ScrollToBottom
                className="absolute bottom-24 right-4 z-10 flex h-10 w-10 items-center justify-center rounded-full border border-zinc-200 bg-white text-zinc-500 shadow-sm active:bg-zinc-50 md:right-6"
                aria-label="回到底部"
            >
                ↓
            </ThreadPrimitive.ScrollToBottom>

            <Composer store={store}/>
        </ThreadPrimitive.Root>
    );
}

function ApprovalCard({store, approval}: {store: ChatStore; approval: PendingApproval}) {
    const [choices, setChoices] = useState<Record<string, boolean>>(() =>
        Object.fromEntries(approval.tool_calls.map(call => [call.key, true])) as Record<string, boolean>);
    const submit = () => {
        const denied = approval.tool_calls.some(
            call => call.awaiting_decision && !(choices[call.key] ?? true));
        const message = denied
            ? window.prompt("拒绝原因（可选）", "") ?? "" : "";
        void store.decide(choices, message);
    };
    return (
        <div className="my-3 rounded-xl border border-amber-200 bg-amber-50 px-3 py-2 text-sm text-amber-900">
            <div className="font-medium">需要审批工具调用</div>
            <div className="mt-2 space-y-2">
                {approval.tool_calls.map(call => {
                    const allowed = choices[call.key] ?? true;
                    return (
                        <div key={call.key}
                             className="rounded-lg border border-amber-200 bg-white px-3 py-2">
                            <div className="flex items-center justify-between gap-2">
                                <div className="min-w-0 truncate text-xs font-medium text-zinc-700">
                                    {call.name}
                                </div>
                                {call.awaiting_decision ? (
                                    <div className="flex shrink-0 gap-1">
                                        <button
                                            type="button"
                                            className={`min-h-8 rounded-lg px-2 text-xs ${
                                                allowed
                                                    ? "bg-zinc-900 text-white"
                                                    : "border border-zinc-200 text-zinc-500"
                                            }`}
                                            onClick={() => setChoices(previous => ({
                                                ...previous, [call.key]: true,
                                            }))}
                                        >
                                            允许
                                        </button>
                                        <button
                                            type="button"
                                            className={`min-h-8 rounded-lg px-2 text-xs ${
                                                !allowed
                                                    ? "bg-red-600 text-white"
                                                    : "border border-zinc-200 text-zinc-500"
                                            }`}
                                            onClick={() => setChoices(previous => ({
                                                ...previous, [call.key]: false,
                                            }))}
                                        >
                                            拒绝
                                        </button>
                                    </div>
                                ) : (
                                    <span className="shrink-0 text-[11px] text-zinc-400">
                                        自动允许
                                    </span>
                                )}
                            </div>
                            <pre className="mt-1 whitespace-pre-wrap break-words text-xs text-zinc-500">
                                {call.arguments}
                            </pre>
                        </div>
                    );
                })}
            </div>
            <div className="mt-3 flex gap-2">
                <button
                    type="button"
                    className="min-h-10 flex-1 rounded-xl bg-zinc-900 px-4 text-sm font-medium text-white active:bg-zinc-700"
                    onClick={submit}
                >
                    提交审批
                </button>
            </div>
        </div>
    );
}

function EmptyState() {
    return (
        <div className="flex flex-1 flex-col items-center justify-center py-16 text-center md:py-24">
            <div className="mb-2 text-2xl font-semibold tracking-tight text-zinc-900">
                Agent
            </div>
            <div className="mb-8 max-w-sm text-sm text-zinc-500">
                可以问时间、让模型调用工具，或随便聊两句。
            </div>
            <div className="flex w-full max-w-md flex-col gap-2">
                <ThreadPrimitive.Suggestion
                    prompt="现在几点？必须调用 getCurrentTime 工具"
                    autoSend
                    className="min-h-11 rounded-xl border border-zinc-200 bg-white px-4 text-left text-sm text-zinc-700 active:bg-zinc-50"
                >
                    现在几点？
                </ThreadPrimitive.Suggestion>
                <ThreadPrimitive.Suggestion
                    prompt="用三句话解释一下什么是 AI Agent"
                    autoSend
                    className="min-h-11 rounded-xl border border-zinc-200 bg-white px-4 text-left text-sm text-zinc-700 active:bg-zinc-50"
                >
                    什么是 AI Agent？
                </ThreadPrimitive.Suggestion>
            </div>
        </div>
    );
}

function UserMessage() {
    return (
        <MessagePrimitive.Root className="flex justify-end py-1.5">
            <div className="max-w-[85%] rounded-2xl bg-zinc-900 px-4 py-2.5 text-[15px] leading-relaxed text-white md:max-w-[75%]">
                <MessagePrimitive.Content components={{Text: PlainText}}/>
            </div>
        </MessagePrimitive.Root>
    );
}

function AssistantMessage({store}: {store: ChatStore}) {
    const message = useMessage();
    const snapshot = useSyncExternalStore(store.subscribe, store.getSnapshot);
    const meta = snapshot.messages.find(item => item.id === message.id);

    return (
        <MessagePrimitive.Root className="flex justify-start py-1.5">
            <div className="w-full max-w-[92%] space-y-2 md:max-w-[85%]">
                <MessagePrimitive.Content
                    components={{
                        Text: AssistantText,
                        Reasoning: ReasoningPart,
                        tools: {Fallback: ToolPart},
                    }}
                />

                {meta?.usage && (
                    <div className="flex flex-wrap gap-x-3 gap-y-1 text-[11px] text-zinc-400">
                        <span>prompt {meta.usage.prompt_tokens ?? "?"}</span>
                        <span>completion {meta.usage.completion_tokens ?? "?"}</span>
                        <span>total {meta.usage.total_tokens ?? "?"}</span>
                    </div>
                )}
            </div>
        </MessagePrimitive.Root>
    );
}

function PlainText({text}: {text: string}) {
    return <div className="whitespace-pre-wrap break-words">{text}</div>;
}

function AssistantText({text, status}: {text: string; status?: {type: string}}) {
    return <MarkdownText text={text}/>;
}

function ReasoningPart({text}: {text: string}) {
    return (
        <details className="rounded-xl border border-zinc-200 bg-white px-3 py-2">
            <summary className="cursor-pointer select-none text-xs font-medium text-zinc-500">
                思考
            </summary>
            <pre className="mt-2 max-h-72 overflow-y-auto whitespace-pre-wrap break-words text-xs leading-relaxed text-zinc-500">
                {text}
            </pre>
        </details>
    );
}

function ToolPart(props: {toolName?: string; argsText?: string}) {
    return (
        <div className="rounded-xl border border-zinc-200 bg-white px-3 py-2 text-xs text-zinc-500">
            <div className="font-medium text-zinc-700">
                工具 {props.toolName ?? "unknown"}
            </div>
            <pre className="mt-1 whitespace-pre-wrap break-words text-zinc-500">
                {props.argsText ?? "{}"}
            </pre>
        </div>
    );
}

function Composer({store}: {store: ChatStore}) {
    const snapshot = useSyncExternalStore(store.subscribe, store.getSnapshot);

    return (
        <ComposerPrimitive.Root className="shrink-0 border-t border-zinc-200 bg-white px-3 pb-[calc(env(safe-area-inset-bottom)+12px)] pt-3 md:px-6">
            <div className="mx-auto flex w-full max-w-3xl items-end gap-2">
                <div className="min-w-0 flex-1 rounded-2xl border border-zinc-300 bg-zinc-50 px-3 py-2 focus-within:border-zinc-500">
                    <ComposerPrimitive.Input
                        className="max-h-40 min-h-8 w-full resize-none bg-transparent text-[15px] leading-6 text-zinc-900 outline-none placeholder:text-zinc-400"
                        rows={1}
                        minRows={1}
                        maxRows={6}
                        submitOnEnter
                        cancelOnEscape
                        placeholder="输入消息..."
                    />
                </div>

                {snapshot.running ? (
                    <ComposerPrimitive.Cancel className="flex h-11 shrink-0 items-center justify-center rounded-2xl border border-red-200 bg-red-50 px-4 text-sm font-medium text-red-600 active:bg-red-100">
                        停止
                    </ComposerPrimitive.Cancel>
                ) : (
                    <ComposerPrimitive.Send className="flex h-11 shrink-0 items-center justify-center rounded-2xl bg-zinc-900 px-5 text-sm font-medium text-white active:bg-zinc-700 disabled:opacity-40">
                        发送
                    </ComposerPrimitive.Send>
                )}
            </div>
        </ComposerPrimitive.Root>
    );
}
