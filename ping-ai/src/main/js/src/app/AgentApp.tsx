import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import {
    AssistantRuntimeProvider,
    useExternalStoreRuntime,
} from "@assistant-ui/react";
import type { AppendMessage } from "@assistant-ui/react";
import {
    createSessionApi,
    createSessionManager,
    toThreadMessage,
    type SessionView,
} from "../sdk";
import { WebSocketChannel } from "../channel/websocketChannel";
import SessionSidebar from "./SessionSidebar";
import ChatThread from "./ChatThread";
import ConfirmDialog from "./ConfirmDialog";
import { MenuIcon, PlusIcon, SparklesIcon, TrashIcon } from "./icons";

function wsUrl(): string {
    const protocol = window.location.protocol === "https:" ? "wss:" : "ws:";
    return `${protocol}//${window.location.host}/v1/channel/ai`;
}

function extractText(content: AppendMessage["content"]): string {
    if (typeof content === "string") {
        return content;
    }
    const parts = Array.isArray(content) ? content : [content];
    return parts
        .filter(part => part && typeof part === "object"
            && (part as {type?: string}).type === "text")
        .map(part => (part as {text: string}).text)
        .join("\n");
}

export default function AgentApp() {
    const sdk = useMemo(() => createSessionManager({
        api: createSessionApi(),
        channel: new WebSocketChannel(wsUrl()),
    }), []);
    const snapshot = useSyncExternalStore(sdk.subscribe, sdk.getSnapshot);
    const [sessions, setSessions] = useState<SessionView[]>([]);
    const [currentId, setCurrentId] = useState<string | null>(null);
    const [sidebarOpen, setSidebarOpen] = useState(false);
    const [deleteTarget, setDeleteTarget] = useState<{id: string; title: string} | null>(null);
    const [error, setError] = useState("");
    const currentIdRef = useRef<string | null>(null);
    const creatingRef = useRef<Promise<SessionView> | null>(null);

    const remember = useCallback((id: string | null) => {
        currentIdRef.current = id;
        setCurrentId(id);
        if (id) {
            localStorage.setItem("ping-ai-session", id);
        } else {
            localStorage.removeItem("ping-ai-session");
        }
    }, []);

    const loadSessions = useCallback(async (): Promise<SessionView[]> => {
        const page = await sdk.findSessions(1, 50);
        setSessions(page.items);
        return page.items;
    }, [sdk]);

    useEffect(() => {
        void loadSessions()
            .then(items => {
                const stored = localStorage.getItem("ping-ai-session");
                const selected = items.find(item => item.id === stored) ?? items[0];
                if (!selected) {
                    return;
                }
                remember(selected.id);
                void sdk.loadSession(selected.id).catch(e => setError(String(e)));
            })
            .catch(e => setError(String(e)));
        return () => sdk.close();
    }, [loadSessions, remember, sdk]);

    const createSession = useCallback(async (): Promise<SessionView> => {
        if (creatingRef.current) {
            return creatingRef.current;
        }
        const creating = sdk.createSession("新会话")
            .then(created => {
                setSessions(previous => [created, ...previous]);
                remember(created.id);
                setSidebarOpen(false);
                sdk.clearSession();
                return created;
            }).finally(() => {
                creatingRef.current = null;
            });
        creatingRef.current = creating;
        return creating;
    }, [remember, sdk]);

    const selectSession = useCallback(async (id: string) => {
        remember(id);
        setSidebarOpen(false);
        setError("");
        try {
            await sdk.loadSession(id);
        } catch (e) {
            setError(String(e));
        }
    }, [remember, sdk]);

    const deleteSession = useCallback(async (id: string) => {
        try {
            await sdk.deleteSession(id);
            const remaining = sessions.filter(session => session.id !== id);
            setSessions(remaining);
            if (currentIdRef.current !== id) {
                return;
            }
            const next = remaining[0];
            remember(next?.id ?? null);
            if (next) {
                await sdk.loadSession(next.id);
            } else {
                sdk.clearSession();
            }
        } catch (e) {
            setError(String(e));
        }
    }, [remember, sessions, sdk]);

    const branchFromMessage = useCallback(async (messageId: string) => {
        try {
            const created = await sdk.branchFromMessage(messageId);
            setSessions(previous => [created, ...previous]);
            remember(created.id);
            setSidebarOpen(false);
            setError("");
        } catch (e) {
            setError(String(e));
        }
    }, [remember, sdk]);

    const rewindToMessage = useCallback(async (messageId: string) => {
        try {
            await sdk.rewindToMessage(messageId);
            setError("");
        } catch (e) {
            setError(String(e));
        }
    }, [sdk]);

    const closeSidebar = useCallback(() => setSidebarOpen(false), []);
    const openSidebar = useCallback(() => setSidebarOpen(true), []);
    const dismissError = useCallback(() => setError(""), []);
    const handleSelect = useCallback((id: string) => {
        void selectSession(id);
    }, [selectSession]);
    const handleCreate = useCallback(() => {
        void createSession().catch(e => setError(String(e)));
    }, [createSession]);
    const handleDelete = useCallback((id: string) => {
        const target = sessions.find(session => session.id === id);
        setDeleteTarget({id, title: target?.title || "新会话"});
    }, [sessions]);
    const cancelDelete = useCallback(() => setDeleteTarget(null), []);
    const confirmDelete = useCallback(() => {
        const target = deleteTarget;
        setDeleteTarget(null);
        if (target) {
            void deleteSession(target.id);
        }
    }, [deleteSession, deleteTarget]);
    const handleBranch = useCallback((messageId: string) => {
        void branchFromMessage(messageId);
    }, [branchFromMessage]);

    const sendMessage = useCallback(async (message: AppendMessage) => {
        try {
            let sessionId = currentIdRef.current;
            if (!sessionId) {
                const created = await createSession();
                sessionId = created.id;
            }
            await sdk.chat(sessionId, extractText(message.content));
        } catch (e) {
            setError(String(e));
        }
    }, [createSession, sdk]);
    const cancelRun = useCallback(() => sdk.cancel(), [sdk]);

    const runtime = useExternalStoreRuntime({
        messages: snapshot.messages,
        isRunning: snapshot.running,
        convertMessage: toThreadMessage,
        onNew: sendMessage,
        onCancel: cancelRun,
    });

    const currentTitle = sessions.find(session => session.id === currentId)?.title
        ?? "新会话";

    return (
        <AssistantRuntimeProvider runtime={runtime}>
            <div className="app-shell flex overflow-hidden bg-[var(--bg-deep)] text-[var(--fg)] md:p-2">
                <SessionSidebar
                    sessions={sessions}
                    currentId={currentId}
                    open={sidebarOpen}
                    onClose={closeSidebar}
                    onSelect={handleSelect}
                    onCreate={handleCreate}
                    onDelete={handleDelete}
                />

                <main className="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden bg-[var(--bg-surface)] md:rounded-[10px] md:border md:border-[var(--border)]">
                    <div className="relative z-20 shrink-0 border-b border-[var(--border)] bg-[var(--bg-deep)] pt-[env(safe-area-inset-top)] md:bg-[var(--bg-surface)] md:pt-0">
                        <header className="flex h-12 items-center gap-2.5 px-3.5 md:h-11 md:gap-2 md:px-4">
                            <button
                                type="button"
                                aria-label="打开会话列表"
                                className="flex h-10 w-10 shrink-0 items-center justify-center rounded-[8px] text-[var(--fg-muted)] transition-colors duration-150 hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95 md:hidden"
                                onClick={openSidebar}
                            >
                                <MenuIcon className="h-4 w-4"/>
                            </button>

                            <div className="min-w-0 flex-1">
                                <div className="flex items-center gap-2">
                                    <h1 className="truncate text-[15px] font-medium tracking-tight text-[var(--fg)] md:text-[13px]">
                                        {currentTitle}
                                    </h1>
                                    {snapshot.running && (
                                        <span className="inline-flex shrink-0 items-center gap-1.5 rounded-full border border-[var(--border)] bg-[var(--bg-deep)] px-1.5 py-0.5 text-[10px] text-[var(--fg-muted)]">
                                            <span className="h-1.5 w-1.5 animate-pulse rounded-full bg-[var(--fg)]"/>
                                            运行中
                                        </span>
                                    )}
                                </div>
                                <div className="hidden truncate text-[11px] leading-4 text-[var(--fg-muted)] sm:block">
                                    {currentId ? `会话 ${currentId.slice(0, 8)}` : "开始一个新的对话"}
                                </div>
                            </div>

                            <div className="hidden items-center gap-1.5 rounded-[6px] border border-[var(--border)] bg-[var(--bg-deep)] px-2 py-1 text-[11px] text-[var(--fg-muted)] sm:flex">
                                <span className="flex h-4 w-4 items-center justify-center rounded-[4px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)]">
                                    <SparklesIcon className="h-2.5 w-2.5"/>
                                </span>
                                WorkBuddy · 混元
                            </div>

                            <button
                                type="button"
                                onClick={handleCreate}
                                className="flex h-10 shrink-0 items-center gap-1.5 rounded-[10px] bg-[var(--contrast-bg)] px-3 text-[13px] font-medium text-[var(--contrast-fg)] transition-opacity duration-150 hover:opacity-85 active:scale-[0.98] md:hidden"
                            >
                                <PlusIcon className="h-3 w-3"/>
                                新建
                            </button>
                        </header>
                    </div>

                    <ChatThread
                        sdk={sdk}
                        error={error}
                        onDismissError={dismissError}
                        onBranch={handleBranch}
                        onRewind={rewindToMessage}
                    />
                </main>
            </div>
            <ConfirmDialog
                open={deleteTarget !== null}
                title="删除会话"
                description={deleteTarget
                    ? `确定要删除“${deleteTarget.title}”吗？删除后无法恢复。`
                    : ""}
                confirmLabel="删除"
                tone="danger"
                icon={<TrashIcon className="h-4 w-4"/>}
                onConfirm={confirmDelete}
                onCancel={cancelDelete}
            />
        </AssistantRuntimeProvider>
    );
}
