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
            <div className="flex h-dvh flex-col bg-[#fafafa] text-zinc-900">
                <header className="flex h-14 shrink-0 items-center gap-2 border-b border-zinc-200 bg-white px-3 md:px-4">
                    <button
                        type="button"
                        aria-label="打开会话列表"
                        className="flex h-10 w-10 items-center justify-center rounded-lg text-xl text-zinc-600 active:bg-zinc-100 md:hidden"
                        onClick={() => setSidebarOpen(true)}
                    >
                        ☰
                    </button>

                    <div className="min-w-0 flex-1">
                        <div className="truncate text-sm font-medium text-zinc-800">
                            {currentTitle}
                        </div>
                        <div className="truncate text-[11px] text-zinc-400">
                            {currentId ? `session ${currentId.slice(0, 8)}` : "未选择会话"}
                        </div>
                    </div>

                    <button
                        type="button"
                        onClick={() => void createSession().catch(e => setError(String(e)))}
                        className="flex h-10 items-center rounded-xl bg-zinc-900 px-3 text-sm font-medium text-white active:bg-zinc-700 md:hidden"
                    >
                        新建
                    </button>
                </header>

                <div className="flex min-h-0 flex-1">
                    <SessionSidebar
                        sessions={sessions}
                        currentId={currentId}
                        open={sidebarOpen}
                        onClose={() => setSidebarOpen(false)}
                        onSelect={id => void selectSession(id)}
                        onCreate={() => void createSession().catch(e => setError(String(e)))}
                        onDelete={id => void deleteSession(id)}
                    />
                    <ChatThread
                        sdk={sdk}
                        error={error}
                        onDismissError={() => setError("")}
                    />
                </div>
            </div>
        </AssistantRuntimeProvider>
    );
}
