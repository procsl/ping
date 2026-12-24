import {
    memo,
    useCallback,
    useEffect,
    useMemo,
    useState,
    useSyncExternalStore,
} from "react";
import {
    MessagePrimitive,
    ThreadPrimitive,
    useComposerRuntime,
    useMessage,
} from "@assistant-ui/react";
import MarkdownText from "./MarkdownText";
import ApprovalCard from "./ApprovalCard";
import ChatComposer from "./ChatComposer";
import type { SessionManager } from "../sdk";
import {
    AlertIcon,
    ArrowDownIcon,
    BranchIcon,
    ChevronDownIcon,
    ClockIcon,
    CloseIcon,
    CodeIcon,
    CopyIcon,
    ListIcon,
    SparklesIcon,
    SparkIcon,
    ToolIcon,
    UndoIcon,
} from "./icons";

type Props = {
    sdk: SessionManager;
    error: string;
    onDismissError: () => void;
    onBranch: (messageId: string) => void;
    onRewind: (messageId: string) => Promise<void>;
};

function ChatThread({
    sdk,
    error,
    onDismissError,
    onBranch,
    onRewind,
}: Props) {
    const pendingApproval = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().pendingApproval,
    );
    const snapshotError = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().error,
    );
    const composerRuntime = useComposerRuntime();
    const displayError = error || snapshotError || "";
    const rewindToInput = useCallback(async (messageId: string, text: string) => {
        composerRuntime.setText(text);
        await onRewind(messageId);
        window.requestAnimationFrame(() => {
            const input = document.querySelector<HTMLTextAreaElement>(
                'textarea[name="input"]');
            input?.focus();
            input?.setSelectionRange(input.value.length, input.value.length);
        });
    }, [composerRuntime, onRewind]);
    const userMessageComponent = useCallback(() => (
        <UserMessage
            sdk={sdk}
            onBranch={onBranch}
            onRewind={(messageId, text) => void rewindToInput(messageId, text)}
        />
    ), [onBranch, rewindToInput, sdk]);
    const assistantMessageComponent = useCallback(
        () => <AssistantMessage sdk={sdk}/>,
        [sdk],
    );
    const messageComponents = useMemo(() => ({
        UserMessage: userMessageComponent,
        AssistantMessage: assistantMessageComponent,
    }), [assistantMessageComponent, userMessageComponent]);

    return (
        <ThreadPrimitive.Root className="thread-backdrop relative flex min-h-0 flex-1 flex-col">
            <ThreadPrimitive.Viewport className="scrollbar-thin relative min-h-0 flex-1 overflow-y-auto">
                <div className="mx-auto flex min-h-full w-full max-w-3xl flex-col px-4 py-6 md:px-8 md:py-8">
                    <ThreadPrimitive.Empty>
                        <EmptyState/>
                    </ThreadPrimitive.Empty>

                    <ThreadPrimitive.Messages components={messageComponents}/>

                    {pendingApproval && (
                        <ApprovalCard
                            key={pendingApproval.questionId}
                            sdk={sdk}
                            approval={pendingApproval}
                        />
                    )}
                </div>
            </ThreadPrimitive.Viewport>

            <ThreadPrimitive.ScrollToBottom
                className="absolute bottom-28 right-4 z-10 flex h-10 w-10 items-center justify-center rounded-full border border-stone-200/90 bg-white/90 text-stone-500 shadow-lg backdrop-blur transition hover:bg-white hover:text-stone-800 md:right-8"
                aria-label="回到底部"
            >
                <ArrowDownIcon className="h-4 w-4"/>
            </ThreadPrimitive.ScrollToBottom>

            {displayError && (
                <div className="shrink-0 px-4 pb-1 md:px-8">
                    <div className="mx-auto w-full max-w-3xl">
                        <ErrorBanner
                            error={displayError}
                            onDismiss={() => {
                                sdk.clearError();
                                onDismissError();
                            }}
                        />
                    </div>
                </div>
            )}

            <ChatComposer sdk={sdk}/>
        </ThreadPrimitive.Root>
    );
}

export default memo(ChatThread);

function ErrorBanner({error, onDismiss}: {
    error: string;
    onDismiss: () => void;
}) {
    return (
        <div className="animate-message-in flex items-center gap-2.5 rounded-2xl border border-red-200/90 bg-red-50/95 px-3.5 py-2.5 text-xs leading-5 text-red-700 shadow-sm">
            <AlertIcon className="h-4 w-4 shrink-0 text-red-500"/>
            <span className="min-w-0 flex-1 break-words">{error}</span>
            <button
                type="button"
                aria-label="关闭错误提示"
                onClick={onDismiss}
                className="flex h-6 w-6 shrink-0 items-center justify-center rounded-lg text-red-400 transition hover:bg-red-100 hover:text-red-600"
            >
                <CloseIcon className="h-3.5 w-3.5"/>
            </button>
        </div>
    );
}

function EmptyState() {
    return (
        <div className="flex flex-1 flex-col items-center justify-center py-10 text-center md:py-16">
            <div className="relative mb-5">
                <div className="absolute inset-0 rounded-2xl bg-emerald-400/20 blur-2xl"/>
                <div className="relative flex h-14 w-14 items-center justify-center rounded-2xl bg-gradient-to-br from-zinc-900 via-zinc-800 to-emerald-900 text-white shadow-xl ring-1 ring-white/10">
                    <SparklesIcon className="h-6 w-6"/>
                </div>
            </div>
            <div className="mb-2 text-[10px] font-semibold uppercase tracking-[0.24em] text-emerald-700/80">
                Ping Agent
            </div>
            <h2 className="mb-2 text-2xl font-semibold tracking-tight text-stone-900 md:text-[28px]">
                今天想让 Agent 做什么？
            </h2>
            <p className="mb-8 max-w-md text-sm leading-6 text-stone-500">
                可以查询实时信息、调用工具，或一起梳理想法。工具执行前会先向你确认。
            </p>
            <div className="grid w-full max-w-xl grid-cols-1 gap-2.5 sm:grid-cols-2">
                <SuggestionCard
                    prompt="现在几点？必须调用 getCurrentTime 工具"
                    title="查询当前时间"
                    description="调用时间工具并等待审批"
                    icon={<ClockIcon className="h-4 w-4"/>}
                />
                <SuggestionCard
                    prompt="用三句话解释一下什么是 AI Agent"
                    title="解释 AI Agent"
                    description="快速了解核心概念"
                    icon={<SparkIcon className="h-4 w-4"/>}
                />
                <SuggestionCard
                    prompt="帮我写一个 Java 虚拟线程示例"
                    title="写一段代码"
                    description="Java 虚拟线程示例"
                    icon={<CodeIcon className="h-4 w-4"/>}
                />
                <SuggestionCard
                    prompt="帮我列一个本周学习计划"
                    title="制定学习计划"
                    description="拆解目标与行动步骤"
                    icon={<ListIcon className="h-4 w-4"/>}
                />
            </div>
        </div>
    );
}

function SuggestionCard({
    prompt,
    title,
    description,
    icon,
}: {
    prompt: string;
    title: string;
    description: string;
    icon: React.ReactNode;
}) {
    return (
        <ThreadPrimitive.Suggestion
            prompt={prompt}
            autoSend
            className="group flex min-h-[74px] items-start gap-3 rounded-2xl border border-stone-200/80 bg-white/80 p-3.5 text-left shadow-[0_1px_2px_rgba(28,25,23,0.04)] transition hover:-translate-y-0.5 hover:border-stone-300 hover:bg-white hover:shadow-md active:translate-y-0"
        >
            <span className="flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-stone-100 text-stone-600 transition group-hover:bg-emerald-50 group-hover:text-emerald-700">
                {icon}
            </span>
            <span className="min-w-0 flex-1">
                <span className="block text-[13px] font-medium text-stone-800">{title}</span>
                <span className="mt-0.5 block text-[11px] leading-5 text-stone-400">
                    {description}
                </span>
            </span>
        </ThreadPrimitive.Suggestion>
    );
}

function UserMessage({
    sdk,
    onBranch,
    onRewind,
}: {
    sdk: SessionManager;
    onBranch: (messageId: string) => void;
    onRewind: (messageId: string, text: string) => void;
}) {
    const message = useMessage();
    const meta = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().messages.find(item => item.id === message.id),
    );
    const busy = useSyncExternalStore(
        sdk.subscribe,
        () => {
            const snapshot = sdk.getSnapshot();
            return snapshot.running || snapshot.pendingApproval !== null;
        },
    );
    const [copied, setCopied] = useState(false);
    if (!meta) {
        return null;
    }
    const copy = async () => {
        try {
            await navigator.clipboard.writeText(meta.text);
            setCopied(true);
            window.setTimeout(() => setCopied(false), 1600);
        } catch {
            setCopied(false);
        }
    };
    const rewind = () => {
        if (window.confirm("撤销到这条消息？此后的消息将被删除，消息内容会回填到输入框。")) {
            onRewind(meta.id, meta.text);
        }
    };
    return (
        <MessagePrimitive.Root className="animate-message-in group flex justify-end py-2">
            <div className="flex max-w-[86%] flex-col items-end gap-1.5 md:max-w-[74%]">
                <div className="rounded-2xl rounded-tr-md bg-zinc-900 px-4 py-2.5 text-[14.5px] leading-relaxed text-white shadow-[0_2px_8px_rgba(28,25,23,0.12)]">
                    <MessagePrimitive.Content components={{Text: PlainText}}/>
                </div>
                <div className="flex items-center gap-0.5 pr-1 text-stone-400 md:opacity-0 md:transition md:group-hover:opacity-100 md:group-focus-within:opacity-100">
                    <MessageActionButton
                        label={copied ? "已复制" : "复制消息"}
                        onClick={() => void copy()}
                    >
                        <CopyIcon className="h-3.5 w-3.5"/>
                    </MessageActionButton>
                    <MessageActionButton
                        label="从此条消息创建新会话"
                        disabled={busy}
                        onClick={() => onBranch(meta.id)}
                    >
                        <BranchIcon className="h-3.5 w-3.5"/>
                    </MessageActionButton>
                    <MessageActionButton
                        label="撤销到这条消息"
                        disabled={busy}
                        onClick={rewind}
                    >
                        <UndoIcon className="h-3.5 w-3.5"/>
                    </MessageActionButton>
                    <span className="ml-1 whitespace-nowrap text-[10px] text-stone-400">
                        {formatMessageTime(meta.createdAt)}
                    </span>
                </div>
            </div>
        </MessagePrimitive.Root>
    );
}

function MessageActionButton({
    label,
    disabled,
    onClick,
    children,
}: {
    label: string;
    disabled?: boolean;
    onClick: () => void;
    children: React.ReactNode;
}) {
    return (
        <button
            type="button"
            aria-label={label}
            title={label}
            disabled={disabled}
            onClick={onClick}
            className="flex h-7 w-7 items-center justify-center rounded-lg text-stone-400 transition hover:bg-stone-200/70 hover:text-stone-700 disabled:pointer-events-none disabled:opacity-35"
        >
            {children}
        </button>
    );
}

function formatMessageTime(date: Date): string {
    const now = new Date();
    const sameDay = date.toDateString() === now.toDateString();
    const time = date.toLocaleTimeString("zh-CN", {
        hour: "2-digit",
        minute: "2-digit",
        hour12: false,
    });
    return sameDay
        ? `今天 ${time}`
        : `${date.getMonth() + 1}月${date.getDate()}日 ${time}`;
}

function AssistantMessage({sdk}: {sdk: SessionManager}) {
    const message = useMessage();
    const meta = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().messages.find(item => item.id === message.id),
    );
    const empty = !meta?.text && !meta?.reasoning && (meta?.tools.length ?? 0) === 0;
    const streaming = meta?.status === "running";

    if (meta?.role === "error") {
        return <ErrorMessage message={meta}/>;
    }

    return (
        <MessagePrimitive.Root className="animate-message-in flex justify-start gap-3 py-2">
            <AssistantAvatar/>
            <div className="min-w-0 flex-1 space-y-1.5">
                <div className="flex flex-wrap items-center gap-2">
                    <span className="text-xs font-semibold text-stone-700">Agent</span>
                    <span className="rounded-md bg-white/75 px-1.5 py-0.5 text-[10px] text-stone-400 ring-1 ring-stone-200/70">
                        WorkBuddy
                    </span>
                    {streaming && (
                        <span className="inline-flex items-center gap-1 text-[10px] text-emerald-700">
                            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-emerald-500"/>
                            {empty ? "正在思考" : "正在回复"}
                        </span>
                    )}
                    {meta?.status === "incomplete" && (
                        <span className="rounded-md bg-stone-100 px-1.5 py-0.5 text-[10px] text-stone-500">
                            已中断
                        </span>
                    )}
                </div>

                <div className="rounded-2xl rounded-tl-md border border-stone-200/80 bg-white px-4 py-3 shadow-[0_1px_3px_rgba(28,25,23,0.04)]">
                    <MessagePrimitive.Content
                        components={{
                            Text: AssistantText,
                            Reasoning: ReasoningPart,
                            tools: {Fallback: ToolPart},
                        }}
                    />

                    {streaming && empty && <TypingIndicator/>}

                    {meta?.usage && <UsageFooter usage={meta.usage}/>}
                </div>
            </div>
        </MessagePrimitive.Root>
    );
}

function ErrorMessage({message}: {message: {id: string; text: string}}) {
    return (
        <MessagePrimitive.Root className="animate-message-in flex justify-start gap-3 py-2">
            <div className="mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-xl bg-red-50 text-red-500 ring-1 ring-red-200/80">
                <AlertIcon className="h-4 w-4"/>
            </div>
            <div className="min-w-0 flex-1 space-y-1.5">
                <div className="flex flex-wrap items-center gap-2">
                    <span className="text-xs font-semibold text-stone-700">Agent</span>
                    <span className="rounded-md bg-red-50 px-1.5 py-0.5 text-[10px] text-red-600 ring-1 ring-red-200/70">
                        回复失败
                    </span>
                </div>
                <div className="rounded-2xl rounded-tl-md border border-red-200/80 bg-red-50/80 px-4 py-3 text-xs leading-6 text-red-700 shadow-[0_1px_3px_rgba(185,28,28,0.05)]">
                    <div className="whitespace-pre-wrap break-words">{message.text}</div>
                </div>
            </div>
        </MessagePrimitive.Root>
    );
}

function AssistantAvatar() {
    return (
        <div className="relative mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-xl bg-gradient-to-br from-zinc-900 via-zinc-800 to-emerald-900 text-white shadow-sm ring-1 ring-white/20">
            <SparklesIcon className="h-4 w-4"/>
        </div>
    );
}

function TypingIndicator() {
    return (
        <div className="flex items-center gap-1.5 py-1.5" aria-label="Agent 正在思考">
            <span className="typing-dot"/>
            <span className="typing-dot"/>
            <span className="typing-dot"/>
        </div>
    );
}

function UsageFooter({usage}: {
    usage: {
        promptTokens?: number;
        completionTokens?: number;
        totalTokens?: number;
    };
}) {
    return (
        <div className="mt-2.5 flex flex-wrap items-center gap-1.5 border-t border-stone-100 pt-2 text-[10px] text-stone-400">
            <span className="font-medium text-stone-500">tokens</span>
            <span className="rounded-md bg-stone-50 px-1.5 py-0.5 ring-1 ring-stone-200/60">
                in {usage.promptTokens ?? "?"}
            </span>
            <span className="rounded-md bg-stone-50 px-1.5 py-0.5 ring-1 ring-stone-200/60">
                out {usage.completionTokens ?? "?"}
            </span>
            <span className="rounded-md bg-stone-50 px-1.5 py-0.5 ring-1 ring-stone-200/60">
                total {usage.totalTokens ?? "?"}
            </span>
        </div>
    );
}

function PlainText({text}: {text: string}) {
    return <div className="whitespace-pre-wrap break-words">{text}</div>;
}

function AssistantText({text, status}: {
    text: string;
    status?: {type: string};
}) {
    return (
        <div className="relative">
            <MarkdownText text={text}/>
            {status?.type === "running" && <span className="stream-caret" aria-hidden="true"/>}
        </div>
    );
}

function ReasoningPart({text, status}: {
    text: string;
    status?: {type: string};
}) {
    const running = status?.type === "running";
    const [open, setOpen] = useState(running);
    useEffect(() => {
        setOpen(running);
    }, [running]);
    return (
        <details
            open={open}
            onToggle={event => setOpen(event.currentTarget.open)}
            className="reasoning-details mb-2.5 rounded-xl border border-stone-200/80 bg-stone-50/70"
        >
            <summary className="flex cursor-pointer list-none items-center gap-1.5 px-3 py-2 text-[11px] font-medium text-stone-500 [&::-webkit-details-marker]:hidden">
                <ChevronDownIcon className="reasoning-chevron h-3.5 w-3.5 text-stone-400"/>
                {running ? "思考中..." : "思考过程"}
            </summary>
            <pre className="scrollbar-thin max-h-72 overflow-y-auto border-t border-stone-200/70 px-3 py-2.5 whitespace-pre-wrap break-words text-[11px] leading-6 text-stone-500">
                {text}
            </pre>
        </details>
    );
}

function ToolPart(props: {
    toolCallId?: string;
    toolName?: string;
    argsText?: string;
    result?: unknown;
    isError?: boolean;
}) {
    const hasResult = props.result !== undefined && props.result !== null;
    const statusLabel = props.isError ? "执行失败" : hasResult ? "已返回" : "等待结果";
    const statusClass = props.isError
        ? "bg-red-50 text-red-600 ring-red-200/80"
        : hasResult
            ? "bg-emerald-50 text-emerald-700 ring-emerald-200/80"
            : "bg-stone-100 text-stone-500 ring-stone-200/80";
    return (
        <details className="tool-details my-2 overflow-hidden rounded-xl border border-stone-200/80 bg-stone-50/80 open:bg-white">
            <summary className="flex cursor-pointer list-none items-center gap-2 px-3 py-2.5 [&::-webkit-details-marker]:hidden">
                <span className="flex h-6 w-6 shrink-0 items-center justify-center rounded-lg bg-white text-stone-500 ring-1 ring-stone-200/80">
                    <ToolIcon className="h-3.5 w-3.5"/>
                </span>
                <span className="text-[11px] font-medium text-stone-500">工具调用</span>
                <code className="min-w-0 flex-1 truncate rounded-md bg-white px-1.5 py-0.5 font-mono text-[10px] text-stone-600 ring-1 ring-stone-200/70">
                    {props.toolName ?? "unknown"}
                </code>
                <span className={`shrink-0 rounded-full px-1.5 py-0.5 text-[10px] ring-1 ${statusClass}`}>
                    {statusLabel}
                </span>
                <ChevronDownIcon className="tool-chevron h-3.5 w-3.5 shrink-0 text-stone-400 transition-transform"/>
            </summary>
            <div className="space-y-2.5 border-t border-stone-200/70 bg-white px-3 py-3">
                <div>
                    <div className="mb-1 text-[10px] font-medium tracking-wide text-stone-400">
                        参数
                    </div>
                    <pre className="scrollbar-thin max-h-56 overflow-auto whitespace-pre-wrap break-words rounded-lg bg-stone-50 px-3 py-2 font-mono text-[10px] leading-5 text-stone-600 ring-1 ring-stone-200/60">
                        {prettyJson(props.argsText ?? "{}")}
                    </pre>
                </div>
                {hasResult && (
                    <div>
                        <div className={`mb-1 text-[10px] font-medium tracking-wide ${
                            props.isError ? "text-red-500" : "text-stone-400"
                        }`}>
                            {props.isError ? "错误" : "结果"}
                        </div>
                        <pre className={`scrollbar-thin max-h-64 overflow-auto whitespace-pre-wrap break-words rounded-lg px-3 py-2 font-mono text-[10px] leading-5 ring-1 ${
                            props.isError
                                ? "bg-red-50/70 text-red-700 ring-red-200/70"
                                : "bg-stone-50 text-stone-600 ring-stone-200/60"
                        }`}>
                            {formatResult(props.result)}
                        </pre>
                    </div>
                )}
            </div>
        </details>
    );
}

function prettyJson(text: string): string {
    try {
        return JSON.stringify(JSON.parse(text), null, 2);
    } catch {
        return text;
    }
}

function formatResult(value: unknown): string {
    if (typeof value === "string") {
        return value;
    }
    try {
        return JSON.stringify(value, null, 2);
    } catch {
        return String(value);
    }
}
