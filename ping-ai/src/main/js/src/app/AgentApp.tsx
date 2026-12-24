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
import { MenuIcon, PlusIcon, SparklesIcon } from "./icons";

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
        if (!window.confirm("删除这个会话？")) {
            return;
        }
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
        void deleteSession(id);
    }, [deleteSession]);
    const handleBranch = useCallback((messageId: string) => {
        void branchFromMessage(messageId);
    }, [branchFromMessage]);

    const runtime = useExternalStoreRuntime({
        messages: snapshot.messages,
        isRunning: snapshot.running,
        convertMessage: toThreadMessage,
        onNew: async (message: AppendMessage) => {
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
        },
        onCancel: async () => sdk.cancel(),
    });

    const currentTitle = sessions.find(session => session.id === currentId)?.title
        ?? "新会话";

    return (
        <AssistantRuntimeProvider runtime={runtime}>
            <div className="flex h-dvh overflow-hidden bg-[#f6f6f3] text-stone-900">
                <SessionSidebar
                    sessions={sessions}
                    currentId={currentId}
                    open={sidebarOpen}
                    onClose={closeSidebar}
                    onSelect={handleSelect}
                    onCreate={handleCreate}
                    onDelete={handleDelete}
                />

                <main className="flex min-w-0 flex-1 flex-col">
                    <header className="relative z-20 flex h-16 shrink-0 items-center gap-3 border-b border-stone-200/80 bg-[#f6f6f3]/85 px-4 backdrop-blur-xl md:px-7">
                        <button
                            type="button"
                            aria-label="打开会话列表"
                            className="flex h-10 w-10 shrink-0 items-center justify-center rounded-xl text-stone-600 transition hover:bg-white hover:text-stone-900 md:hidden"
                            onClick={openSidebar}
                        >
                            <MenuIcon className="h-5 w-5"/>
                        </button>

                        <div className="min-w-0 flex-1">
                            <div className="flex items-center gap-2">
                                <h1 className="truncate text-[15px] font-semibold tracking-tight text-stone-900">
                                    {currentTitle}
                                </h1>
                                {snapshot.running && (
                                    <span className="inline-flex shrink-0 items-center gap-1.5 rounded-full bg-emerald-50 px-2 py-0.5 text-[10px] font-medium text-emerald-700 ring-1 ring-emerald-200/70">
                                        <span className="relative flex h-1.5 w-1.5">
                                            <span className="absolute inline-flex h-full w-full animate-ping rounded-full bg-emerald-400 opacity-70"/>
                                            <span className="relative inline-flex h-1.5 w-1.5 rounded-full bg-emerald-500"/>
                                        </span>
                                        运行中
                                    </span>
                                )}
                            </div>
                            <div className="mt-0.5 truncate text-[11px] text-stone-400">
                                {currentId ? `会话 ${currentId.slice(0, 8)}` : "开始一个新的对话"}
                            </div>
                        </div>

                        <div className="hidden items-center gap-2 rounded-xl bg-white/75 px-3 py-1.5 text-[11px] text-stone-500 ring-1 ring-stone-200/80 backdrop-blur sm:flex">
                            <span className="flex h-5 w-5 items-center justify-center rounded-md bg-gradient-to-br from-zinc-900 to-emerald-900 text-white">
                                <SparklesIcon className="h-3 w-3"/>
                            </span>
                            WorkBuddy · 混元
                        </div>

                        <button
                            type="button"
                            onClick={handleCreate}
                            className="flex h-9 shrink-0 items-center gap-1.5 rounded-xl bg-zinc-900 px-3 text-xs font-medium text-white shadow-sm transition hover:bg-zinc-800 active:scale-[0.98] md:hidden"
                        >
                            <PlusIcon className="h-3.5 w-3.5"/>
                            新建
                        </button>
                    </header>

                    <ChatThread
                        sdk={sdk}
                        error={error}
                        onDismissError={dismissError}
                        onBranch={handleBranch}
                        onRewind={rewindToMessage}
                    />
                </main>
            </div>
        </AssistantRuntimeProvider>
    );
}
