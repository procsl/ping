import {
    memo,
    useCallback,
    useEffect,
    useMemo,
    useRef,
    useState,
    useSyncExternalStore,
} from "react";
import {
    INTERNAL,
    MessagePrimitive,
    ThreadPrimitive,
    useAui,
    useAuiState,
} from "@assistant-ui/react";
import MarkdownText from "./MarkdownText";
import ApprovalCard from "./ApprovalCard";
import ChatComposer from "./ChatComposer";
import ConfirmDialog from "./ConfirmDialog";
import ConnectionBanner from "./ConnectionBanner";
import MessageAttachments from "./MessageAttachments";
import SmoothDetails from "./SmoothDetails";
import TurnRail from "./TurnRail";
import {copyText} from "./clipboard";
import {useSmoothAutoScroll} from "./useSmoothAutoScroll";
import type {AgentConfigView, ModelConfigView,
    ProviderCatalogGroup, SessionManager} from "../sdk";
import AgentAvatar from "./AgentAvatar";
import { buildAssistantFooterMeta } from "./assistantMeta";
import { iconButtonClassName } from "./ui";
import {parseToolArgs, resolveToolView, resultTextOf} from "./toolViews/registry";
import {
    AlertIcon,
    ArrowDownIcon,
    BranchIcon,
    CheckIcon,
    ChevronDownIcon,
    ClockIcon,
    CloseIcon,
    CodeIcon,
    CopyIcon,
    ListIcon,
    SparkIcon,
    UndoIcon,
} from "./icons";

type Props = {
    sdk: SessionManager;
    agent: AgentConfigView | null;
    error: string;
    onDismissError: () => void;
    onBranch: (messageId: string) => void;
    onRewind: (messageId: string) => Promise<void>;
    models: ModelConfigView[];
    defaultModelId: number | null;
    modelId: number | null;
    modelName: string | null;
    modelLabel?: string | null;
    onModelChange: (modelId: number | null, modelName: string | null) => void;
    fetchCatalog: (refresh?: boolean) => Promise<ProviderCatalogGroup[]>;
    reasoningEffort: string;
    onReasoningChange: (effort: string) => void;
};

function ChatThread({
    sdk,
    agent,
    error,
    onDismissError,
    onBranch,
    onRewind,
    models,
    defaultModelId,
    modelId,
    modelName,
    modelLabel,
    onModelChange,
    fetchCatalog,
    reasoningEffort,
    onReasoningChange,
}: Props) {
    const pendingApproval = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().pendingApproval,
    );
    const snapshotError = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().error,
    );
    const sessionId = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().sessionId,
    );
    const running = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().running,
    );
    const messages = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().messages,
    );
    const loading = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().loading,
    );
    const lastUserMessageId = useMemo(() => {
        for (let index = messages.length - 1; index >= 0; index -= 1) {
            if (messages[index].role === "user") {
                return messages[index].id;
            }
        }
        return "";
    }, [messages]);
    const {viewportRef, showJump, scrollToBottom, scrollToElement} = useSmoothAutoScroll(
        sessionId,
        lastUserMessageId,
        running,
    );
    const turns = useMemo(() => messages
        .filter(message => message.role === "user")
        .map(message => ({
            id: message.id,
            title: summarizeTurnTitle(message.text || message.attachments?.[0]?.name || ""),
        }))
        .filter(turn => turn.title), [messages]);
    const selectTurn = useCallback((messageId: string) => {
        const viewport = viewportRef.current;
        if (!viewport) {
            return;
        }
        const target = viewport.querySelector<HTMLElement>(
            `[data-turn-id="${messageId}"]`,
        );
        if (target) {
            scrollToElement(target, 20);
        }
    }, [scrollToElement, viewportRef]);
    const aui = useAui();
    const displayError = error || snapshotError || "";
    const rewindToInput = useCallback(async (messageId: string, text: string) => {
        aui.composer.setText(text);
        await onRewind(messageId);
        window.requestAnimationFrame(() => {
            const input = document.querySelector<HTMLTextAreaElement>(
                'textarea[name="input"]');
            input?.focus();
            input?.setSelectionRange(input.value.length, input.value.length);
        });
    }, [aui, onRewind]);


    return (
        <ThreadPrimitive.Root className="thread-backdrop relative flex min-h-0 flex-1 flex-col">
            <div className="relative flex min-h-0 flex-1">
                <ThreadPrimitive.Viewport
                    ref={viewportRef}
                    autoScroll={false}
                    className="viewport-smooth scrollbar-thin relative min-h-0 w-full flex-1 overflow-y-auto"
                >
                    <div className="mx-auto flex min-h-full w-full max-w-[720px] flex-col px-4 py-5 sm:px-6 sm:py-6">
                        {loading ? (
                            <ThreadLoadingSkeleton/>
                        ) : (
                            <ThreadPrimitive.Empty>
                                <EmptyState agent={agent}/>
                            </ThreadPrimitive.Empty>
                        )}

                        <ThreadPrimitive.Messages>
                            {({message}) => {
                                if (message.role === "user") {
                                    return (
                                        <UserMessage
                                            sdk={sdk}
                                            onBranch={onBranch}
                                            onRewind={(messageId, text) => void rewindToInput(messageId, text)}
                                        />
                                    );
                                }
                                if (message.role === "assistant") {
                                    return <AssistantMessage sdk={sdk} agent={agent} modelLabel={modelLabel}/>;
                                }
                                return null;
                            }}
                        </ThreadPrimitive.Messages>

                        {pendingApproval && (
                            <ApprovalCard
                                key={pendingApproval.questionId}
                                sdk={sdk}
                                approval={pendingApproval}
                            />
                        )}
                    </div>
                </ThreadPrimitive.Viewport>
                <TurnRail
                    turns={turns}
                    viewportRef={viewportRef}
                    onSelectTurn={selectTurn}
                />
            </div>

            <ConnectionBanner sdk={sdk}/>

            {displayError && (
                <div className="shrink-0 px-4 pb-1.5 sm:px-6 sm:pb-1">
                    <div className="mx-auto w-full max-w-[720px]">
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

            <div className="relative shrink-0">
                {showJump && (
                    <button
                        type="button"
                        onClick={scrollToBottom}
                        className="animate-jump-in absolute bottom-full left-1/2 z-10 mb-2 flex h-10 -translate-x-1/2 items-center gap-1.5 rounded-full border border-[var(--border)] bg-[var(--bg-surface)] px-4 text-[12px] font-medium text-[var(--fg-muted)] shadow-[var(--shadow)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95 sm:h-9 sm:px-3 sm:text-[11px]"
                        aria-label="回到底部"
                        title="回到底部"
                    >
                        <ArrowDownIcon className="h-3.5 w-3.5"/>
                        回到底部
                    </button>
                )}
                <ChatComposer
                    sdk={sdk}
                    agentName={agent?.name ?? "Ping Agent"}
                    models={models}
                    defaultModelId={defaultModelId}
                    modelId={modelId}
                    modelName={modelName}
                    onModelChange={onModelChange}
                    fetchCatalog={fetchCatalog}
                    reasoningEffort={reasoningEffort}
                    onReasoningChange={onReasoningChange}
                />
            </div>
        </ThreadPrimitive.Root>
    );
}

export default memo(ChatThread);

function ErrorBanner({error, onDismiss}: {
    error: string;
    onDismiss: () => void;
}) {
    return (
        <div className="animate-message-in flex items-center gap-2.5 rounded-[10px] border border-[var(--danger-border)] bg-[var(--danger-bg)] px-3.5 py-2.5 text-[12px] leading-5 text-[var(--danger-fg)] sm:rounded-[8px] sm:px-3 sm:py-2">
            <AlertIcon className="h-3.5 w-3.5 shrink-0 text-[var(--danger-fg)]"/>
            <span className="min-w-0 flex-1 break-words">{error}</span>
            <button
                type="button"
                aria-label="关闭错误提示"
                onClick={onDismiss}
                className="flex h-9 w-9 shrink-0 items-center justify-center rounded-[6px] text-[var(--danger-fg)] transition-colors hover:bg-[var(--danger-bg-strong)] hover:text-[var(--danger-fg)] sm:h-7 sm:w-7"
            >
                <CloseIcon className="h-3.5 w-3.5"/>
            </button>
        </div>
    );
}

function EmptyState({agent}: {agent: AgentConfigView | null}) {
    return (
        <div className="flex flex-1 flex-col items-center justify-center py-6 text-center sm:py-10 md:py-14">
            <div className="hero-rise relative mb-4" style={{animationDelay: "30ms"}}>
                <div className="flex h-11 w-11 items-center justify-center overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg)] shadow-[var(--shadow)] sm:h-12 sm:w-12">
                    <AgentAvatar agent={agent} iconClassName="h-5 w-5"/>
                </div>
            </div>
            <div
                className="hero-rise mb-2 text-[10px] font-medium uppercase tracking-[0.16em] text-[var(--fg-muted)]"
                style={{animationDelay: "80ms"}}
            >
                {agent?.name ?? "Ping Agent"}
            </div>
            <h2
                className="hero-rise mb-2 text-[20px] font-medium tracking-tight text-[var(--fg)] sm:text-[24px]"
                style={{animationDelay: "120ms"}}
            >
                今天想让 Agent 做什么？
            </h2>
            <p
                className="hero-rise mb-5 max-w-[20rem] text-[13px] leading-5 text-[var(--fg-muted)] sm:mb-7 sm:max-w-md"
                style={{animationDelay: "160ms"}}
            >
                可以查询实时信息、调用工具，或一起梳理想法。工具执行前会先向你确认。
            </p>
            <div className="no-scrollbar -mx-3 flex w-[calc(100%+1.5rem)] snap-x gap-2 overflow-x-auto px-3 pb-1 sm:mx-0 sm:grid sm:w-full sm:max-w-[640px] sm:grid-cols-2 sm:overflow-visible sm:px-0 sm:pb-0">
                <SuggestionCard
                    prompt="现在几点？必须调用 getCurrentTime 工具"
                    title="查询当前时间"
                    description="调用时间工具并等待审批"
                    icon={<ClockIcon className="h-4 w-4"/>}
                    delay={200}
                />
                <SuggestionCard
                    prompt="用三句话解释一下什么是 AI Agent"
                    title="解释 AI Agent"
                    description="快速了解核心概念"
                    icon={<SparkIcon className="h-4 w-4"/>}
                    delay={240}
                />
                <SuggestionCard
                    prompt="帮我写一个 Java 虚拟线程示例"
                    title="写一段代码"
                    description="Java 虚拟线程示例"
                    icon={<CodeIcon className="h-4 w-4"/>}
                    delay={280}
                />
                <SuggestionCard
                    prompt="帮我列一个本周学习计划"
                    title="制定学习计划"
                    description="拆解目标与行动步骤"
                    icon={<ListIcon className="h-4 w-4"/>}
                    delay={320}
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
    delay = 0,
}: {
    prompt: string;
    title: string;
    description: string;
    icon: React.ReactNode;
    delay?: number;
}) {
    return (
        <ThreadPrimitive.Suggestion
            prompt={prompt}
            autoSend
            style={{animationDelay: `${delay}ms`}}
            className="hero-rise group flex min-h-[62px] w-[228px] shrink-0 snap-start items-start gap-2.5 rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] p-3 text-left transition-colors duration-150 hover:bg-[var(--fill-soft)] active:scale-[0.99] sm:min-h-[68px] sm:w-auto"
        >
            <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-[6px] bg-[var(--fill-soft)] text-[var(--fg-muted)] transition-colors group-hover:text-[var(--fg)]">
                {icon}
            </span>
            <span className="min-w-0 flex-1">
                <span className="block text-[12.5px] font-medium leading-[18px] text-[var(--fg)]">{title}</span>
                <span className="mt-0.5 block text-[11px] leading-4 text-[var(--fg-muted)]">
                    {description}
                </span>
            </span>
        </ThreadPrimitive.Suggestion>
    );
}

function ThreadLoadingSkeleton() {
    return (
        <div className="animate-pulse space-y-6 py-4" aria-label="正在加载会话消息">
            <div className="flex justify-end">
                <div className="h-10 w-48 rounded-[12px] bg-[var(--fill-soft)]"/>
            </div>
            <div className="flex items-start gap-3">
                <div className="h-6 w-6 rounded-[6px] bg-[var(--fill-soft)]"/>
                <div className="flex-1 space-y-2.5 py-1">
                    <div className="h-3 w-24 rounded bg-[var(--fill-soft)]"/>
                    <div className="h-3 w-4/5 rounded bg-[var(--fill-soft)]"/>
                    <div className="h-3 w-3/5 rounded bg-[var(--fill-soft)]"/>
                </div>
            </div>
        </div>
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
    const messageId = useAuiState(s => s.message.id);
    const meta = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().messages.find(item => item.id === messageId),
    );
    const busy = useSyncExternalStore(
        sdk.subscribe,
        () => {
            const snapshot = sdk.getSnapshot();
            return snapshot.running || snapshot.pendingApproval !== null;
        },
    );
    const [copied, setCopied] = useState(false);
    const [rewindOpen, setRewindOpen] = useState(false);
    if (!meta) {
        return null;
    }
    const copy = async () => {
        const done = await copyText(meta.text);
        if (!done) {
            setCopied(false);
            return;
        }
        setCopied(true);
        window.setTimeout(() => setCopied(false), 1600);
    };
    const rewind = () => setRewindOpen(true);
    const confirmRewind = () => {
        setRewindOpen(false);
        onRewind(meta.id, meta.text);
    };
    return (
        <MessagePrimitive.Root data-turn-id={meta.id} className="animate-message-in group flex justify-end py-2 sm:py-2">
            <div className="flex max-w-[90%] flex-col items-end gap-1.5 sm:max-w-[86%] sm:gap-1.5 md:max-w-[76%]">
                <div className="flex items-center gap-2 pr-0.5">
                    <span className="text-[12px] font-medium leading-4 text-[var(--fg-muted)]">用户</span>
                    <span className="flex h-6 w-6 shrink-0 items-center justify-center overflow-hidden rounded-[6px] border border-[var(--border)]">
                        <AgentAvatar agent={{name: "用户"}}/>
                    </span>
                </div>
                {meta.text.trim() && (
                    <div className="rounded-[12px] rounded-br-[4px] border border-[var(--border)] bg-[var(--bg-deep)] px-3.5 py-2.5 text-[14px] leading-[22px] text-[var(--fg)] sm:rounded-[10px] sm:px-3 sm:py-2 sm:text-[13px] sm:leading-[20px]">
                        <MessagePrimitive.Parts>
                            {({part}) => part.type === "text" && part.text
                                ? <PlainText text={part.text}/>
                                : <></>}
                        </MessagePrimitive.Parts>
                    </div>
                )}
                <MessageAttachments items={meta.attachments}/>
                <div className="flex items-center gap-1 pr-0.5 text-[var(--fg-muted)] transition-opacity duration-150 sm:gap-0.5 md:opacity-0 md:group-hover:opacity-100 md:group-focus-within:opacity-100">
                    <MessageActionButton
                        label={copied ? "已复制" : "复制消息"}
                        onClick={() => void copy()}
                    >
                        <CopyIcon className="h-4 w-4"/>
                    </MessageActionButton>
                    <MessageActionButton
                        label="从此条消息创建新会话"
                        disabled={busy}
                        onClick={() => onBranch(meta.id)}
                    >
                        <BranchIcon className="h-4 w-4"/>
                    </MessageActionButton>
                    <MessageActionButton
                        label="撤销到这条消息"
                        disabled={busy}
                        onClick={rewind}
                    >
                        <UndoIcon className="h-4 w-4"/>
                    </MessageActionButton>
                    <span className="ml-1.5 whitespace-nowrap text-[10px] text-[var(--fg-faint)] sm:ml-1">
                        {formatMessageTime(meta.createdAt)}
                    </span>
                </div>
            </div>
            <ConfirmDialog
                open={rewindOpen}
                title="撤销到这条消息"
                description="此后的消息将被删除，这条消息的内容会回填到输入框。"
                confirmLabel="撤销并回填"
                tone="danger"
                icon={<UndoIcon className="h-4 w-4"/>}
                onConfirm={confirmRewind}
                onCancel={() => setRewindOpen(false)}
            />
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
            className="flex h-11 w-11 items-center justify-center rounded-[8px] text-[var(--fg-muted)] transition-colors duration-150 hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95 disabled:pointer-events-none disabled:opacity-35 sm:rounded-[6px] md:h-7 md:w-7"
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

function summarizeTurnTitle(text: string): string {
    const line = text.trim().split(/\r?\n/)
        .map(item => item.trim())
        .find(Boolean) ?? "";
    const normalized = line.replace(/\s+/g, " ");
    return normalized.length <= 80 ? normalized : `${normalized.slice(0, 80)}…`;
}

function AssistantMessage({sdk, agent, modelLabel}: {
    sdk: SessionManager;
    agent: AgentConfigView | null;
    modelLabel?: string | null;
}) {
    const messageId = useAuiState(s => s.message.id);
    const meta = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().messages.find(item => item.id === messageId),
    );
    const empty = !meta?.text && !meta?.reasoning && (meta?.tools.length ?? 0) === 0;
    const streaming = meta?.status === "running";

    if (meta?.role === "error") {
        return <ErrorMessage message={meta} agent={agent}/>;
    }

    return (
        <MessagePrimitive.Root className="animate-message-in flex justify-start gap-2.5 py-3 sm:gap-3 sm:py-2.5">
            <AssistantAvatar agent={agent}/>
            <div className="min-w-0 flex-1 space-y-2 sm:space-y-1.5">
                <div className="flex flex-wrap items-center gap-2 sm:gap-1.5">
                    <span className="text-[13px] font-medium text-[var(--fg)] sm:text-[12px]">
                        {agent?.name ?? "Agent"}
                    </span>
                    {streaming && (
                        <span className="inline-flex items-center gap-1 text-[10px] text-[var(--fg-muted)]">
                            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--fg-muted)]"/>
                            {empty ? "正在思考" : "正在回复"}
                        </span>
                    )}
                    {meta?.status === "incomplete" && (
                        <span className="rounded-[4px] border border-[var(--border)] px-1.5 py-0.5 text-[10px] leading-none text-[var(--fg-muted)]">
                            已中断
                        </span>
                    )}
                </div>

                <div className="space-y-2 sm:space-y-1.5">
                    <MessagePrimitive.Parts>
                        {({part}) => {
                            if (part.type === "text") {
                                return part.text ? (
                                    <AssistantText
                                        text={part.text}
                                        status={part.status ?? {type: "complete"}}
                                    />
                                ) : <></>;
                            }
                            if (part.type === "reasoning") {
                                return part.text ? (
                                    <ReasoningPart text={part.text} status={part.status}/>
                                ) : <></>;
                            }
                            if (part.type === "tool-call") {
                                return (
                                    <ToolPart
                                        toolCallId={part.toolCallId}
                                        toolName={part.toolName}
                                        argsText={part.argsText}
                                        result={part.result}
                                        isError={part.isError}
                                    />
                                );
                            }
                            return null;
                        }}
                    </MessagePrimitive.Parts>

                    {streaming && empty && <TypingIndicator/>}

                    {!streaming && meta && meta.text.trim() ? (
                        <AssistantFooter text={meta.text} durationMs={meta.durationMs} usage={meta.usage} modelLabel={modelLabel}/>
                    ) : null}
                </div>
            </div>
        </MessagePrimitive.Root>
    );
}

function ErrorMessage({message, agent}: {
    message: {id: string; text: string};
    agent: AgentConfigView | null;
}) {
    return (
        <MessagePrimitive.Root className="animate-message-in flex justify-start gap-2.5 py-3 sm:gap-3 sm:py-2.5">
            <AssistantAvatar agent={agent}/>
            <div className="min-w-0 flex-1 space-y-2 sm:space-y-1.5">
                <div className="flex flex-wrap items-center gap-2 sm:gap-1.5">
                    <span className="text-[13px] font-medium text-[var(--fg)] sm:text-[12px]">{agent?.name ?? "Agent"}</span>
                    <span className="ui-badge border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]">
                        回复失败
                    </span>
                </div>
                <div className="rounded-[10px] border border-[var(--danger-border)] bg-[var(--danger-bg)] px-3.5 py-3 text-[12px] leading-5 text-[var(--danger-fg)] sm:rounded-[8px] sm:px-3 sm:py-2.5">
                    <div className="whitespace-pre-wrap break-words">{message.text}</div>
                </div>
            </div>
        </MessagePrimitive.Root>
    );
}

function AssistantAvatar({agent}: {agent: AgentConfigView | null}) {
    return (
        <div className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center overflow-hidden rounded-[6px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]">
            <AgentAvatar agent={agent}/>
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

function AssistantFooter({text, durationMs, usage, modelLabel}: {
    text: string;
    durationMs?: number;
    usage?: {
        promptTokens?: number;
        completionTokens?: number;
        totalTokens?: number;
    };
    modelLabel?: string | null;
}) {
    const [copied, setCopied] = useState(false);
    const copy = async () => {
        const done = await copyText(text);
        if (!done) {
            return;
        }
        setCopied(true);
        window.setTimeout(() => setCopied(false), 1600);
    };
    const label = buildAssistantFooterMeta(modelLabel, durationMs);
    const tokenHint = usage
        ? `Tokens：输入 ${usage.promptTokens ?? "?"} · 输出 ${usage.completionTokens ?? "?"} · 共 ${usage.totalTokens ?? "?"}`
        : undefined;
    return (
        <div className="mt-2 flex min-h-7 items-center gap-1.5 text-[var(--fg-muted)]" title={tokenHint}>
            <button
                type="button"
                onClick={() => void copy()}
                aria-label={copied ? "已复制回复" : "复制回复"}
                title={copied ? "已复制" : "复制回复"}
                className={iconButtonClassName("sm")}
            >
                {copied
                    ? <CheckIcon className="h-3.5 w-3.5 text-[var(--fg)]"/>
                    : <CopyIcon className="h-3.5 w-3.5"/>}
            </button>
            {label && (
                <span className="min-w-0 truncate text-[12px] leading-4">{label}</span>
            )}
        </div>
    );
}

function PlainText({text}: {text: string}) {
    return <div className="whitespace-pre-wrap break-words">{text}</div>;
}

function AssistantText({text, status}: {
    text: string;
    status: {type: string};
}) {
    const part = INTERNAL.useSmooth(
        {type: "text", text, status} as Parameters<typeof INTERNAL.useSmooth>[0],
        true,
    );
    return (
        <MarkdownText
            text={part.text}
            status={part.status.type === "running" ? "running" : "complete"}
        />
    );
}

function ReasoningPart({text, status}: {
    text: string;
    status?: {type: string};
}) {
    const running = status?.type === "running";
    const [open, setOpen] = useState(running);
    const [duration, setDuration] = useState<number | undefined>(undefined);
    const startRef = useRef<number | null>(null);

    useEffect(() => {
        if (running) {
            if (startRef.current === null) {
                startRef.current = Date.now();
            }
            setOpen(true);
            return;
        }
        if (startRef.current !== null) {
            setDuration(Math.max(1, Math.round((Date.now() - startRef.current) / 1000)));
            startRef.current = null;
        }
        const timer = window.setTimeout(() => setOpen(false), 1000);
        return () => window.clearTimeout(timer);
    }, [running]);

    const label = running
        ? "思考中..."
        : duration !== undefined
            ? `已思考 ${duration} 秒`
            : "思考过程";

    return (
        <SmoothDetails
            open={open}
            onOpenChange={setOpen}
            className="reasoning-details mb-3 rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] sm:mb-2 sm:rounded-[8px]"
            summaryClassName="flex min-h-11 cursor-pointer list-none items-center gap-2 px-3.5 py-2.5 text-[13px] font-medium text-[var(--fg-muted)] transition-colors duration-150 hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:bg-[var(--fill)] sm:min-h-0 sm:gap-1.5 sm:px-3 sm:py-2 sm:text-[12px] [&::-webkit-details-marker]:hidden"
            summary={(
                <>
                    <ChevronDownIcon className="reasoning-chevron h-4 w-4 shrink-0 text-[var(--fg-faint)] sm:h-3.5 sm:w-3.5"/>
                    <span>{label}</span>
                </>
            )}
        >
            <pre className="scrollbar-thin max-h-64 overflow-y-auto whitespace-pre-wrap break-words border-t border-[var(--border)] bg-transparent px-3.5 py-3 text-[13px] leading-[22px] text-[var(--fg-muted)] sm:max-h-72 sm:px-3 sm:py-2.5 sm:text-[12px] sm:leading-5">
                {text}
            </pre>
        </SmoothDetails>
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
    const isError = props.isError === true;
    const toolName = props.toolName ?? "unknown";
    const args = useMemo(() => parseToolArgs(props.argsText), [props.argsText]);
    const resultText = useMemo(() => resultTextOf(props.result), [props.result]);
    const view = useMemo(() => resolveToolView({
        toolName,
        args,
        rawArgs: props.argsText ?? "",
        result: props.result,
        resultText,
        isError,
        hasResult,
        running: !hasResult && !isError,
        mode: "chat",
    }), [args, hasResult, isError, props.argsText, props.result, resultText, toolName]);
    const statusLabel = isError ? "执行失败" : hasResult ? "已返回" : "等待结果";
    const statusClass = isError
        ? "bg-[var(--danger-bg)] text-[var(--danger-fg)] ring-[var(--danger-border)]"
        : "bg-[var(--fill-soft)] text-[var(--fg-muted)] ring-[var(--border)]";
    const statusIcon = isError
        ? <CloseIcon className="h-3 w-3"/>
        : hasResult
            ? <CheckIcon className="h-3 w-3"/>
            : <ClockIcon className="h-3 w-3"/>;
    return (
        <SmoothDetails
            className="tool-details my-3 overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] open:bg-[var(--bg-surface)] sm:my-2 sm:rounded-[8px]"
            summaryClassName="flex min-h-11 cursor-pointer list-none items-center gap-2.5 px-3.5 py-2.5 transition-colors duration-150 hover:bg-[var(--fill-soft)] active:bg-[var(--fill)] sm:min-h-0 sm:gap-2 sm:px-3 sm:py-2 [&::-webkit-details-marker]:hidden"
            summary={(
                <>
                    <span className="flex h-6 w-6 shrink-0 items-center justify-center rounded-[6px] border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg-muted)] sm:h-5 sm:w-5 sm:rounded-[5px]">
                        {view.icon}
                    </span>
                    <span className="min-w-0 flex-1">
                        <span className="block truncate text-[13px] font-medium leading-5 text-[var(--fg)] sm:text-[12px]">
                            {view.title}
                        </span>
                        {view.subtitle && (
                            <span className={`block truncate text-[10px] leading-4 text-[var(--fg-muted)] ${
                                view.subtitleMono ? "font-mono" : ""
                            }`}>
                                {view.subtitle}
                            </span>
                        )}
                    </span>
                    <span className={`inline-flex shrink-0 items-center gap-1 rounded-[4px] px-1.5 py-0.5 text-[10px] font-medium ring-1 ${statusClass}`}>
                        {statusIcon}
                        {statusLabel}
                    </span>
                    <ChevronDownIcon className="tool-chevron h-4 w-4 shrink-0 text-[var(--fg-faint)] sm:h-3.5 sm:w-3.5"/>
                </>
            )}
        >
            {view.body && (
                <div className="border-t border-[var(--border)] bg-[var(--bg-surface)] px-3.5 py-3.5 sm:px-3 sm:py-3">
                    {view.body}
                </div>
            )}
        </SmoothDetails>
    );
}
