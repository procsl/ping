import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import {
    AssistantRuntimeProvider,
    useExternalStoreRuntime,
} from "@assistant-ui/react";
import type { AppendMessage, Attachment } from "@assistant-ui/react";
import {createConfigApi,
    createFileApi,
    createMediaAttachmentAdapter,
    createSessionApi,
    createSessionManager,
    readAttachmentModelMeta,
    toThreadMessage,
    type AgentConfigView,
    type FileAttachment,
    type ModelConfigView,
    type SessionConfigInput,
    type SessionConfigView,
    type SessionView} from "../sdk";
import type {ProviderCatalogGroup} from "../sdk";
import { WebSocketChannel } from "../channel/websocketChannel";
import SessionSidebar from "./SessionSidebar";
import ChatThread from "./ChatThread";
import ConfirmDialog from "./ConfirmDialog";
import ConfigDialog from "./ConfigDialog";
import SessionConfigDialog from "./SessionConfigDialog";
import AgentAvatar from "./AgentAvatar";
import ThemeSwitcher from "./ThemeSwitcher";
import { resolveModelDisplayLabel } from "./modelPickerUtils";
import { iconButtonClassName } from "./ui";
import { MenuIcon, SettingsIcon, TrashIcon } from "./icons";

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
    const sessionApi = useMemo(() => createSessionApi(), []);
    const sdk = useMemo(() => createSessionManager({
        api: sessionApi,
        channel: new WebSocketChannel(wsUrl()),
    }), [sessionApi]);
    const configApi = useMemo(() => createConfigApi(), []);
    const fileApi = useMemo(() => createFileApi(), []);
    const attachmentAdapter = useMemo(() => createMediaAttachmentAdapter(fileApi), [fileApi]);
    const snapshot = useSyncExternalStore(sdk.subscribe, sdk.getSnapshot);
    const [sessions, setSessions] = useState<SessionView[]>([]);
    const [agents, setAgents] = useState<AgentConfigView[]>([]);
    const [models, setModels] = useState<ModelConfigView[]>([]);
    const [catalogGroups, setCatalogGroups] = useState<ProviderCatalogGroup[] | null>(null);
    const [selectedAgentId, setSelectedAgentId] = useState<number | null>(null);
    const [selectedModelId, setSelectedModelId] = useState<number | null>(() => {
        const stored = localStorage.getItem("ping-ai-model");
        const value = Number(stored ?? "");
        return stored && Number.isFinite(value) ? value : null;
    });
    const [selectedModelName, setSelectedModelName] = useState<string | null>(() =>
        localStorage.getItem("ping-ai-model") ? localStorage.getItem("ping-ai-model-name") : null);
    const [reasoningEffort, setReasoningEffort] = useState(
        () => localStorage.getItem("ping-ai-reasoning") ?? "default");
    const [draftConfirmations, setDraftConfirmations] =
        useState<Record<string, boolean> | null>(null);
    const [currentId, setCurrentId] = useState<string | null>(null);
    const [sidebarOpen, setSidebarOpen] = useState(false);
    const [configOpen, setConfigOpen] = useState(false);
    const [sessionConfigOpen, setSessionConfigOpen] = useState(false);
    const [deleteTarget, setDeleteTarget] = useState<{id: string; title: string} | null>(null);
    const [error, setError] = useState("");
    const currentIdRef = useRef<string | null>(null);
    const creatingRef = useRef<Promise<SessionView> | null>(null);

    const remember = useCallback((id: string | null, pushUrl = false) => {
        currentIdRef.current = id;
        setCurrentId(id);
        if (id) {
            localStorage.setItem("ping-ai-session", id);
        } else {
            localStorage.removeItem("ping-ai-session");
        }
        const url = new URL(window.location.href);
        if (id) {
            url.searchParams.set("session", id);
        } else {
            url.searchParams.delete("session");
        }
        if (url.href !== window.location.href) {
            if (pushUrl) {
                window.history.pushState(window.history.state, "", url);
            } else {
                window.history.replaceState(window.history.state, "", url);
            }
        }
    }, []);

    const loadSessionModelSettings = useCallback(async (sessionId: string): Promise<void> => {
        try {
            const config = await sdk.sessionConfig(sessionId);
            if (currentIdRef.current !== sessionId) {
                return;
            }
            setSelectedModelId(config.modelId ?? null);
            setSelectedModelName(config.modelName ?? null);
            setReasoningEffort(config.reasoningEffort ?? "default");
            if (config.agentId !== null) {
                setSelectedAgentId(config.agentId);
            }
        } catch {
            // 配置读取失败时保留当前默认值
        }
    }, [sdk]);

    const loadSessions = useCallback(async (): Promise<SessionView[]> => {
        const page = await sdk.findSessions(1, 50);
        setSessions(page.items);
        return page.items;
    }, [sdk]);

    const loadConfig = useCallback(async (): Promise<void> => {
        const [nextAgents, nextModels] = await Promise.all([
            configApi.findAgents(),
            configApi.findModels(),
        ]);
        setAgents(nextAgents);
        setModels(nextModels);
        setSelectedAgentId(previous => {
            if (previous !== null && nextAgents.some(agent => agent.id === previous)) {
                return previous;
            }
            const stored = Number(localStorage.getItem("ping-ai-agent") ?? "");
            const selected = nextAgents.find(agent => agent.id === stored)
                ?? nextAgents.find(agent => agent.defaultAgent)
                ?? nextAgents[0];
            return selected?.id ?? null;
        });
    }, [configApi]);

    useEffect(() => {
        void loadConfig().catch(e => setError(String(e)));
    }, [loadConfig]);

    useEffect(() => {
        void loadSessions()
            .then(async items => {
                const fromUrl = new URLSearchParams(window.location.search).get("session");
                const stored = localStorage.getItem("ping-ai-session");
                let chosen = items.find(item => item.id === fromUrl)
                    ?? items.find(item => item.id === stored);
                const candidateId = fromUrl ?? stored;
                if (!chosen && candidateId) {
                    try {
                        const found = await sdk.findSession(candidateId);
                        if (found?.id) {
                            setSessions(previous => previous.some(item => item.id === found.id)
                                ? previous : [found, ...previous]);
                            chosen = found;
                        }
                    } catch {
                    }
                }
                const selected = chosen ?? items[0];
                if (!selected) {
                    return;
                }
                remember(selected.id);
                if (selected.agentId !== null) {
                    setSelectedAgentId(selected.agentId);
                    localStorage.setItem("ping-ai-agent", String(selected.agentId));
                }
                void loadSessionModelSettings(selected.id);
                void sdk.loadSession(selected.id).catch(e => setError(String(e)));
            })
            .catch(e => setError(String(e)));
        return () => sdk.close();
    }, [loadSessions, loadSessionModelSettings, remember, sdk]);

    const createSession = useCallback(async (): Promise<SessionView> => {
        if (creatingRef.current) {
            return creatingRef.current;
        }
        const creating = sdk.createSession("新会话", selectedAgentId, draftConfirmations)
            .then(async created => {
                if (selectedModelId !== null || selectedModelName !== null || reasoningEffort !== "default") {
                    await sdk.updateSessionConfig(created.id, {
                        agentId: created.agentId ?? selectedAgentId,
                        modelId: selectedModelId,
                        modelName: selectedModelName,
                        reasoningEffort,
                        toolConfirmations: draftConfirmations,
                    });
                }
                setSessions(previous => [created, ...previous]);
                remember(created.id);
                if (created.agentId !== null) {
                    setSelectedAgentId(created.agentId);
                    localStorage.setItem("ping-ai-agent", String(created.agentId));
                }
                setDraftConfirmations(null);
                setSidebarOpen(false);
                sdk.clearSession();
                return created;
            }).finally(() => {
                creatingRef.current = null;
            });
        creatingRef.current = creating;
        return creating;
    }, [draftConfirmations, reasoningEffort, remember, sdk, selectedAgentId, selectedModelId, selectedModelName]);

    const selectSession = useCallback(async (id: string, pushUrl = true) => {
        remember(id, pushUrl);
        const session = sessions.find(item => item.id === id);
        if (session?.agentId !== undefined && session.agentId !== null) {
            setSelectedAgentId(session.agentId);
            localStorage.setItem("ping-ai-agent", String(session.agentId));
        }
        setSidebarOpen(false);
        setError("");
        try {
            await Promise.all([sdk.loadSession(id), loadSessionModelSettings(id)]);
        } catch (e) {
            setError(String(e));
        }
    }, [loadSessionModelSettings, remember, sessions, sdk]);

    useEffect(() => {
        const onPopState = () => {
            const id = new URLSearchParams(window.location.search).get("session");
            if (id && id !== currentIdRef.current) {
                void selectSession(id, false);
            }
        };
        window.addEventListener("popstate", onPopState);
        return () => window.removeEventListener("popstate", onPopState);
    }, [selectSession]);

    const selectAgent = useCallback((id: number) => {
        setSelectedAgentId(id);
        localStorage.setItem("ping-ai-agent", String(id));
        remember(null);
        sdk.clearSession();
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
                await Promise.all([sdk.loadSession(next.id), loadSessionModelSettings(next.id)]);
            } else {
                sdk.clearSession();
            }
        } catch (e) {
            setError(String(e));
        }
    }, [loadSessionModelSettings, remember, sessions, sdk]);

    const branchFromMessage = useCallback(async (messageId: string) => {
        const originSessionId = currentIdRef.current;
        try {
            const created = await sdk.branchFromMessage(messageId);
            setSessions(previous => previous.some(item => item.id === created.id)
                ? previous : [created, ...previous]);
            setSidebarOpen(false);
            setError("");
            if (currentIdRef.current === originSessionId) {
                remember(created.id);
                await loadSessionModelSettings(created.id);
            }
        } catch (e) {
            setError(String(e));
        }
    }, [loadSessionModelSettings, remember, sdk]);

    const rewindToMessage = useCallback(async (messageId: string) => {
        try {
            await sdk.rewindToMessage(messageId);
            setError("");
        } catch (e) {
            setError(String(e));
            throw e;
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
            const attachments: FileAttachment[] = (message.attachments ?? []).map(item => {
                const meta = readAttachmentModelMeta(item, item.id);
                return {
                    id: item.id,
                    name: item.name,
                    contentType: item.contentType ?? "application/octet-stream",
                    size: meta.size,
                };
            });
            const fileIds = attachments.map(item => item.id);
            const modelFileIds = (message.attachments ?? []).flatMap(item =>
                readAttachmentModelMeta(item, item.id).modelFileIds);
            const hasDerived = modelFileIds.length !== fileIds.length
                || modelFileIds.some((id, idx) => id !== fileIds[idx]);
            await sdk.chat(
                sessionId,
                extractText(message.content),
                fileIds,
                attachments,
                hasDerived ? modelFileIds : undefined,
            );
        } catch (e) {
            setError(String(e));
        }
    }, [createSession, sdk]);
    const cancelRun = useCallback(() => sdk.cancel(), [sdk]);

    const handleSubmitFollowUp = useCallback(async (
        mode: "queue" | "steer",
        first: boolean,
        text: string,
        rawAttachments: Attachment[],
    ) => {
        try {
            let sessionId = currentIdRef.current;
            if (!sessionId) {
                const created = await createSession();
                sessionId = created.id;
            }
            const sent = [];
            for (const item of rawAttachments) {
                sent.push(await attachmentAdapter.send(item as Parameters<typeof attachmentAdapter.send>[0]));
            }
            const fileIds = sent.map(item => item.id);
            const customIds = sent.flatMap(item =>
                readAttachmentModelMeta(item, item.id).modelFileIds);
            const hasDerived = customIds.length !== fileIds.length
                || customIds.some((id, idx) => id !== fileIds[idx]);
            await sdk.queueOrSteer(
                sessionId,
                text,
                fileIds,
                hasDerived ? customIds : undefined,
                mode,
                first,
            );
        } catch (e) {
            setError(String(e instanceof Error ? e.message : e));
            throw e;
        }
    }, [attachmentAdapter, createSession, sdk]);

    const runtime = useExternalStoreRuntime({
        messages: snapshot.messages,
        isRunning: snapshot.running,
        isLoading: snapshot.loading,
        isSendDisabled: snapshot.loading,
        adapters: {attachments: attachmentAdapter},
        activeRunId: snapshot.activeRunId ?? undefined,
        convertMessage: toThreadMessage,
        onNew: sendMessage,
        onCancel: cancelRun,
    });

    const currentTitle = sessions.find(session => session.id === currentId)?.title
        ?? "新会话";
    const statusLabel = snapshot.reconnecting
        ? "恢复消息中"
        : snapshot.channelState !== "connected"
            ? (snapshot.channelState === "offline" ? "网络已断开" : "连接已断开")
            : snapshot.running ? "运行中" : null;
    const currentSession = sessions.find(session => session.id === currentId) ?? null;
    const activeAgentId = currentSession?.agentId ?? selectedAgentId;
    const currentAgent = agents.find(agent => agent.id === activeAgentId)
        ?? agents.find(agent => agent.defaultAgent)
        ?? agents[0]
        ?? null;
    const currentModel = models.find(model => model.id === currentAgent?.modelId) ?? null;
    const headerModelText = selectedModelName
        ?? (selectedModelId !== null
            ? models.find(model => model.id === selectedModelId)?.model
            : currentModel?.model ?? null);
    const sessionModelLabel = useMemo(
        () => resolveModelDisplayLabel({
            modelId: selectedModelId,
            modelName: selectedModelName,
            defaultModelId: currentAgent?.modelId ?? null,
            models,
            groups: catalogGroups,
        }),
        [catalogGroups, currentAgent?.modelId, selectedModelName, models, selectedModelId],
    );
    const modelSettingsRef = useRef({
        modelId: selectedModelId,
        modelName: selectedModelName,
        reasoningEffort,
    });
    modelSettingsRef.current = {
        modelId: selectedModelId,
        modelName: selectedModelName,
        reasoningEffort,
    };
    const configSaveChainRef = useRef<Promise<void>>(Promise.resolve());

    const applyConfirmedConfig = useCallback((sessionId: string, saved: SessionConfigView) => {
        if (currentIdRef.current !== sessionId) {
            return;
        }
        const nextModelId = saved.modelId ?? null;
        const nextModelName = nextModelId === null ? null : saved.modelName ?? null;
        const nextEffort = saved.reasoningEffort || "default";
        modelSettingsRef.current = {
            modelId: nextModelId,
            modelName: nextModelName,
            reasoningEffort: nextEffort,
        };
        setSelectedModelId(nextModelId);
        setSelectedModelName(nextModelName);
        setReasoningEffort(nextEffort);
        if (nextModelId === null) {
            localStorage.removeItem("ping-ai-model");
            localStorage.removeItem("ping-ai-model-name");
        } else {
            localStorage.setItem("ping-ai-model", String(nextModelId));
            if (nextModelName) {
                localStorage.setItem("ping-ai-model-name", nextModelName);
            } else {
                localStorage.removeItem("ping-ai-model-name");
            }
        }
        localStorage.setItem("ping-ai-reasoning", nextEffort);
        if (saved.agentId !== null) {
            setSelectedAgentId(saved.agentId);
            localStorage.setItem("ping-ai-agent", String(saved.agentId));
        }
        setSessions(previous => previous.map(item =>
            item.id === sessionId ? {...item, agentId: saved.agentId} : item));
    }, []);

    const saveSessionConfigViaQueue = useCallback((sessionId: string, input: Partial<SessionConfigInput>) => {
        const run = configSaveChainRef.current.then(async () => {
            const current = await sdk.sessionConfig(sessionId);
            const saved = await sdk.updateSessionConfig(sessionId, {
                agentId: input.agentId !== undefined ? input.agentId : current.agentId,
                modelId: input.modelId !== undefined ? input.modelId : current.modelId ?? null,
                modelName: input.modelName !== undefined ? input.modelName : current.modelName,
                reasoningEffort: input.reasoningEffort !== undefined
                    ? input.reasoningEffort : current.reasoningEffort ?? "default",
                toolConfirmations: input.toolConfirmations !== undefined
                    ? input.toolConfirmations : current.toolConfirmations,
            });
            applyConfirmedConfig(sessionId, saved);
            return saved;
        });
        configSaveChainRef.current = run.then(() => undefined, () => undefined);
        return run;
    }, [applyConfirmedConfig, sdk]);

    const reconcileSessionConfig = useCallback(async (sessionId: string) => {
        try {
            const actual = await sdk.sessionConfig(sessionId);
            applyConfirmedConfig(sessionId, actual);
        } catch {
        }
    }, [applyConfirmedConfig, sdk]);

    const applyModelSettings = useCallback((patch: {
        modelId?: number | null;
        modelName?: string | null;
        reasoningEffort?: string;
    }) => {
        const current = modelSettingsRef.current;
        const next = {
            modelId: patch.modelId !== undefined ? patch.modelId : current.modelId,
            modelName: patch.modelName !== undefined ? patch.modelName : current.modelName,
            reasoningEffort: patch.reasoningEffort !== undefined
                ? patch.reasoningEffort : current.reasoningEffort,
        };
        if (next.modelId === null) {
            next.modelName = null;
        }
        modelSettingsRef.current = next;
        setSelectedModelId(next.modelId);
        setSelectedModelName(next.modelName);
        setReasoningEffort(next.reasoningEffort);

        const sessionId = currentIdRef.current;
        if (!sessionId) {
            return;
        }
        void saveSessionConfigViaQueue(sessionId, {
            modelId: next.modelId,
            modelName: next.modelName,
            reasoningEffort: next.reasoningEffort,
        }).catch(async e => {
            setError(String(e));
            await reconcileSessionConfig(sessionId);
        });
    }, [reconcileSessionConfig, saveSessionConfigViaQueue]);

    const handleComposerAgentChange = useCallback((nextAgentId: number) => {
        setSelectedAgentId(nextAgentId);
        const sessionId = currentIdRef.current;
        if (!sessionId) {
            localStorage.setItem("ping-ai-agent", String(nextAgentId));
            return;
        }
        void saveSessionConfigViaQueue(sessionId, {agentId: nextAgentId}).catch(async cause => {
            setError(String(cause));
            await reconcileSessionConfig(sessionId);
        });
    }, [reconcileSessionConfig, saveSessionConfigViaQueue]);

    const handleModelChange = useCallback((nextModelId: number | null, nextModelName: string | null) => {
        applyModelSettings({modelId: nextModelId, modelName: nextModelName});
    }, [applyModelSettings]);

    const handleReasoningChange = useCallback((nextEffort: string) => {
        applyModelSettings({reasoningEffort: nextEffort});
    }, [applyModelSettings]);

    const fetchCatalog = useCallback(
        async (refresh?: boolean) => {
            const groups = await configApi.fetchModelCatalog(refresh);
            setCatalogGroups(groups);
            return groups;
        },
        [configApi],
    );

    useEffect(() => {
        void fetchCatalog(false).catch(() => undefined);
    }, [fetchCatalog]);

    const handleAgentsChanged = useCallback(async () => {
        await loadConfig();
    }, [loadConfig]);

    const handleModelsChanged = useCallback(async () => {
        await loadConfig();
        try {
            const groups = await configApi.fetchModelCatalog(true);
            setCatalogGroups(groups);
        } catch {
        }
    }, [configApi, loadConfig]);

    const handleSessionConfigSaved = (saved: SessionConfigView) => {
        if (currentId && currentIdRef.current === currentId) {
            applyConfirmedConfig(currentId, saved);
            return;
        }
        if (saved.agentId !== null) {
            setSelectedAgentId(saved.agentId);
            localStorage.setItem("ping-ai-agent", String(saved.agentId));
        }
        setDraftConfirmations(saved.toolConfirmations);
    };

    return (
        <AssistantRuntimeProvider runtime={runtime}>
            <div className="app-shell flex overflow-hidden bg-[var(--bg-deep)] text-[var(--fg)] md:p-2">
                <SessionSidebar
                    sessions={sessions}
                    agent={currentAgent}
                    agents={agents}
                    currentId={currentId}
                    open={sidebarOpen}
                    onClose={closeSidebar}
                    onSelect={handleSelect}
                    onCreate={handleCreate}
                    onDelete={handleDelete}
                    onSelectAgent={selectAgent}
                    onOpenSettings={() => setConfigOpen(true)}
                />

                <main className="flex min-h-0 min-w-0 flex-1 flex-col overflow-hidden bg-[var(--bg-surface)] md:rounded-[10px] md:border md:border-[var(--border)]">
                    <div className="relative z-20 shrink-0 border-b border-[var(--border)] bg-[var(--bg-deep)] pt-[env(safe-area-inset-top)] md:bg-[var(--bg-surface)] md:pt-0">
                        <header className="flex h-12 items-center gap-2.5 px-3.5 md:h-11 md:gap-2 md:px-4">
                            <button
                                type="button"
                                aria-label="打开会话列表"
                                className={`${iconButtonClassName("md")} md:hidden`}
                                onClick={openSidebar}
                            >
                                <MenuIcon className="h-4 w-4"/>
                            </button>

                            <div className="min-w-0 flex-1">
                                <div className="flex items-center gap-2">
                                    <h1 className="truncate text-[15px] font-medium tracking-tight text-[var(--fg)] md:text-[13px]">
                                        {currentTitle}
                                    </h1>
                                    {statusLabel && (
                                        <span className="inline-flex shrink-0 items-center gap-1.5 rounded-full border border-[var(--border)] bg-[var(--bg-deep)] px-1.5 py-0.5 text-[10px] text-[var(--fg-muted)]">
                                            <span className={`h-1.5 w-1.5 rounded-full ${snapshot.running || snapshot.reconnecting ? "animate-pulse bg-[var(--fg)]" : "bg-[var(--warning)]"}`}/>
                                            {statusLabel}
                                        </span>
                                    )}
                                </div>
                                <div className="hidden truncate text-[11px] leading-4 text-[var(--fg-muted)] sm:block">
                                    {currentId ? `会话 ${currentId.slice(0, 8)}` : "开始一个新的对话"}
                                </div>
                            </div>

                            <div className="flex items-center gap-1">
                                <div className="hidden items-center gap-1.5 rounded-[6px] border border-[var(--border)] bg-[var(--bg-deep)] px-2 py-1 text-[11px] text-[var(--fg-muted)] sm:flex">
                                    <span className="flex h-4 w-4 shrink-0 items-center justify-center overflow-hidden rounded-[4px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)]">
                                        <AgentAvatar agent={currentAgent} iconClassName="h-2.5 w-2.5"/>
                                    </span>
                                    <span className="max-w-[140px] truncate">
                                        {currentAgent?.name ?? "Ping Agent"}
                                        {headerModelText ? ` · ${headerModelText}` : ""}
                                    </span>
                                </div>
                                <ThemeSwitcher/>
                                <button
                                    type="button"
                                    aria-label="打开会话配置"
                                    title="会话配置"
                                    onClick={() => setSessionConfigOpen(true)}
                                    className={iconButtonClassName("md")}
                                >
                                    <SettingsIcon className="h-4 w-4"/>
                                </button>
                            </div>
                        </header>
                    </div>

                    <ChatThread
                        sdk={sdk}
                        agent={currentAgent}
                        agents={agents}
                        onAgentChange={handleComposerAgentChange}
                        error={error}
                        onDismissError={dismissError}
                        onBranch={handleBranch}
                        onRewind={rewindToMessage}
                        models={models}
                        catalog={catalogGroups}
                        defaultModelId={currentAgent?.modelId ?? null}
                        modelId={selectedModelId}
                        modelName={selectedModelName}
                        modelLabel={sessionModelLabel}
                        onModelChange={handleModelChange}
                        fetchCatalog={fetchCatalog}
                        reasoningEffort={reasoningEffort}
                        onReasoningChange={handleReasoningChange}
                        onSubmitFollowUp={handleSubmitFollowUp}
                    />
                </main>
            </div>
            <ConfigDialog
                open={configOpen}
                api={configApi}
                fileApi={fileApi}
                agents={agents}
                models={models}
                onClose={() => setConfigOpen(false)}
                onAgentsChanged={handleAgentsChanged}
                onModelsChanged={handleModelsChanged}
            />
            <SessionConfigDialog
                open={sessionConfigOpen}
                session={currentSession}
                agents={agents}
                models={models}
                configApi={configApi}
                sessionApi={sessionApi}
                initialAgentId={selectedAgentId}
                initialToolConfirmations={draftConfirmations}
                onClose={() => setSessionConfigOpen(false)}
                onSaveConfig={saveSessionConfigViaQueue}
                onSaved={handleSessionConfigSaved}
            />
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
