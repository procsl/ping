import { useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore } from "react";
import {
    AssistantRuntimeProvider,
    useAui,
    useAuiState,
    useRemoteThreadListRuntime,
} from "@assistant-ui/react";
import type { Attachment } from "@assistant-ui/react";
import {
    createConfigApi,
    createFileApi,
    createSessionApi,
    createSettingsApi,
    createWorkspaceApi,
    type AgentConfigView,
    type ConfigApi,
    type FileApi,
    type ModelConfigView,
    type PermissionRuleInput,
    type SessionApi,
    type SessionUpdateInput,
    type SessionView,
    type SettingsApi,
    type WorkspaceApi,
    type WorkspaceCatalogView,
} from "../sdk";
import {
    createMediaAttachmentAdapter,
    createThreadListAdapter,
    readAttachmentModelMeta,
    type DraftThreadConfig,
} from "../adapters";
import type { ProviderCatalogGroup } from "../sdk";
import { WebSocketChannel } from "../channel/websocketChannel";
import { RestfulChannel } from "../channel/restfulChannel";
import { FallbackChannel } from "../channel/fallbackChannel";
import SessionSidebar from "./SessionSidebar";
import ChatThread from "./ChatThread";
import ConfirmDialog from "./ConfirmDialog";
import ConfigDialog from "./ConfigDialog";
import SessionConfigDialog from "./SessionConfigDialog";
import {
    GLOBAL_SCOPE,
    SETTING_KEYS,
    parseAgentId,
    parseDefaultModelRef,
    parseReasoningEffort,
} from "./settings/settingsModel";
import AgentAvatar from "./AgentAvatar";
import ThemeSwitcher from "./ThemeSwitcher";
import { resolveModelDisplayLabel } from "./modelPickerUtils";
import { iconButtonClassName } from "./ui";
import { MenuIcon, SettingsIcon, TrashIcon } from "./icons";
import { ThreadSessionPool } from "./threadSessionPool";
import { createBoundThreadRuntimeHook } from "./useBoundThreadRuntime";

function wsUrl(): string {
    const protocol = window.location.protocol === "https:" ? "wss:" : "ws:";
    return `${protocol}//${window.location.host}/v1/channel/ai`;
}

type WorkspaceProps = {
    fileApi: FileApi;
    attachmentAdapter: ReturnType<typeof createMediaAttachmentAdapter>;
    sessionApi: SessionApi;
    configApi: ConfigApi;
    settingsApi: SettingsApi;
    workspaceApi: WorkspaceApi;
    pool: ThreadSessionPool;
    draftConfigRef: {current: DraftThreadConfig};
    error: string;
    onErrorChange: (message: string) => void;
};

export default function AgentApp() {
    const channel = useMemo(() => {
        const ws = new WebSocketChannel(wsUrl());
        const rest = new RestfulChannel();
        const restPreferred = new URLSearchParams(window.location.search).get("transport") === "rest";
        return restPreferred ? new FallbackChannel(rest, ws) : new FallbackChannel(ws, rest);
    }, []);
    const sessionApi = useMemo(() => createSessionApi({transport: channel}), [channel]);
    const workspaceApi = useMemo(() => createWorkspaceApi({transport: channel}), [channel]);
    const configApi = useMemo(() => createConfigApi(), []);
    const settingsApi = useMemo(() => createSettingsApi(), []);
    const fileApi = useMemo(() => createFileApi(), []);
    const attachmentAdapter = useMemo(() => createMediaAttachmentAdapter(fileApi), [fileApi]);
    const pool = useMemo(() => new ThreadSessionPool({api: sessionApi, channel}), [sessionApi, channel]);
    const draftConfigRef = useRef<DraftThreadConfig>({});
    const [error, setError] = useState("");

    const [currentId, setCurrentId] = useState<string | null>(() => {
        const fromUrl = new URLSearchParams(window.location.search).get("session");
        return fromUrl ?? localStorage.getItem("ping-ai-session");
    });
    const currentIdRef = useRef<string | null>(currentId);

    const remember = useCallback((id: string | null) => {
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
            window.history.replaceState(window.history.state, "", url);
        }
    }, []);

    useEffect(() => {
        return () => {
            pool.dispose();
            channel.close();
        };
    }, [pool, channel]);

    const threadListAdapter = useMemo(() => createThreadListAdapter({
        sessionApi,
        getDraftConfig: () => draftConfigRef.current,
        onError: cause => setError(cause instanceof Error ? cause.message : String(cause)),
    }), [sessionApi]);

    const boundThreadRuntime = useMemo(() => createBoundThreadRuntimeHook({pool, attachmentAdapter}), [pool, attachmentAdapter]);

    const onThreadIdChange = useCallback((remoteId: string | undefined) => {
        const nextId = remoteId ?? null;
        if (nextId !== currentIdRef.current) {
            remember(nextId);
        }
    }, [remember]);

    const runtime = useRemoteThreadListRuntime({
        adapter: threadListAdapter,
        runtimeHook: boundThreadRuntime,
        threadId: currentId ?? undefined,
        onThreadIdChange,
    });

    return (
        <AssistantRuntimeProvider runtime={runtime}>
            <AgentWorkspace
                fileApi={fileApi}
                attachmentAdapter={attachmentAdapter}
                sessionApi={sessionApi}
                configApi={configApi}
                settingsApi={settingsApi}
                workspaceApi={workspaceApi}
                pool={pool}
                draftConfigRef={draftConfigRef}
                error={error}
                onErrorChange={setError}
            />
        </AssistantRuntimeProvider>
    );
}


function AgentWorkspace({
    fileApi,
    attachmentAdapter,
    sessionApi,
    configApi,
    settingsApi,
    workspaceApi,
    pool,
    draftConfigRef,
    error,
    onErrorChange,
}: WorkspaceProps) {
    const aui = useAui();
    const [agents, setAgents] = useState<AgentConfigView[]>([]);
    const [models, setModels] = useState<ModelConfigView[]>([]);
    const [catalogGroups, setCatalogGroups] = useState<ProviderCatalogGroup[] | null>(null);
    const [selectedAgentId, setSelectedAgentId] = useState<number | null>(null);
    const [selectedModelId, setSelectedModelId] = useState<number | null>(null);
    const [selectedModelName, setSelectedModelName] = useState<string | null>(null);
    const [reasoningEffort, setReasoningEffort] = useState("default");
    const [draftConfirmations, setDraftConfirmations] =
        useState<Record<string, boolean> | null>(null);
    const [draftPermissionRules, setDraftPermissionRules] =
        useState<PermissionRuleInput[] | null>(null);
    const [workspaceCatalog, setWorkspaceCatalog] = useState<WorkspaceCatalogView | null>(null);
    const [selectedWorkspaceId, setSelectedWorkspaceId] = useState<string | null>(null);
    const [activeWorkspace, setActiveWorkspace] = useState<{id: string; name: string} | null>(null);
    const [sidebarOpen, setSidebarOpen] = useState(false);
    const [configOpen, setConfigOpen] = useState(false);
    const [sessionConfigOpen, setSessionConfigOpen] = useState(false);
    const [deleteTarget, setDeleteTarget] = useState<{id: string; title: string} | null>(null);

    const activeLocalItemId = useAuiState(s =>
        s.threads.threadItems.find(item =>
            item.id === s.threads.mainThreadId || item.remoteId === s.threads.mainThreadId)?.id
            ?? s.threads.mainThreadId);
    const activeRemoteId = useAuiState(s =>
        s.threads.threadItems.find(item =>
            item.id === s.threads.mainThreadId || item.remoteId === s.threads.mainThreadId)?.remoteId ?? null);
    const activeTitle = useAuiState(s =>
        s.threads.threadItems.find(item =>
            item.id === s.threads.mainThreadId || item.remoteId === s.threads.mainThreadId)?.title) ?? "新会话";
    const switchErrorText = useAuiState(s => {
        const failure = s.threads.switchError;
        if (!failure) return "";
        return failure.error instanceof Error ? failure.error.message : String(failure.error);
    });

    useEffect(() => {
        if (switchErrorText) {
            onErrorChange(switchErrorText);
        }
    }, [switchErrorText, onErrorChange]);

    const activeSdk = useMemo(() =>
        pool.getForThread(activeLocalItemId), [activeLocalItemId, pool]);
    const activeSnapshot = useSyncExternalStore(activeSdk.subscribe, activeSdk.getSnapshot);

    draftConfigRef.current = {
        agentId: selectedAgentId,
        modelId: selectedModelId,
        modelName: selectedModelName,
        reasoningEffort,
        toolConfirmations: draftConfirmations,
        permissionRules: draftPermissionRules,
        workspaceId: selectedWorkspaceId,
    };

    useEffect(() => {
        if (configOpen) return;
        let cancelled = false;
        void workspaceApi.findCatalog().then(catalog => {
            if (cancelled) return;
            setWorkspaceCatalog(catalog);
            setSelectedWorkspaceId(prev => prev && catalog.items.some(item => item.id === prev)
                ? prev : catalog.defaultId);
        }).catch(() => undefined);
        return () => { cancelled = true; };
    }, [workspaceApi, configOpen]);

    useEffect(() => {
        if (!activeRemoteId) {
            setActiveWorkspace(null);
            return;
        }
        let cancelled = false;
        void sessionApi.findSession(activeRemoteId).then(view => {
            if (cancelled) return;
            setActiveWorkspace(view.workspaceId
                ? {id: view.workspaceId, name: view.workspaceName ?? view.workspaceId} : null);
        }).catch(() => undefined);
        return () => { cancelled = true; };
    }, [activeRemoteId, sessionApi]);

    const loadConfig = useCallback(async () => {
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
            return null;
        });
    }, [configApi]);

    useEffect(() => {
        void loadConfig().catch(cause => onErrorChange(String(cause)));
    }, [loadConfig, onErrorChange]);

    useEffect(() => {
        if (activeRemoteId) {
            return;
        }
        let cancelled = false;
        void settingsApi.resolve([GLOBAL_SCOPE]).then(resolved => {
            if (cancelled) {
                return;
            }
            const values = resolved.values;
            const defaultAgentId = parseAgentId(values[SETTING_KEYS.agentDefaultId]);
            const defaultModel = parseDefaultModelRef(values[SETTING_KEYS.modelDefaultRef]);
            const defaultEffort = parseReasoningEffort(values[SETTING_KEYS.reasoningEffort]);
            if (defaultAgentId !== null) {
                setSelectedAgentId(previous => previous ?? defaultAgentId);
            }
            setSelectedModelId(previous => previous ?? defaultModel.configId);
            setSelectedModelName(previous => previous ?? (defaultModel.configId === null ? null : defaultModel.modelName));
            setReasoningEffort(previous => previous === "default" ? defaultEffort : previous);
        }).catch(() => undefined);
        return () => {
            cancelled = true;
        };
    }, [activeRemoteId, settingsApi]);

    const fetchCatalog = useCallback(async (refresh?: boolean) => {
        const groups = await configApi.fetchModelCatalog(refresh);
        setCatalogGroups(groups);
        return groups;
    }, [configApi]);

    useEffect(() => {
        void fetchCatalog(false).catch(() => undefined);
    }, [fetchCatalog]);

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

    const applyModelState = useCallback((
        modelId: number | null,
        modelName: string | null,
        effort: string,
    ) => {
        const normalizedName = modelId === null ? null : modelName;
        modelSettingsRef.current = {
            modelId,
            modelName: normalizedName,
            reasoningEffort: effort,
        };
        setSelectedModelId(modelId);
        setSelectedModelName(normalizedName);
        setReasoningEffort(effort);
    }, []);

    useEffect(() => {
        if (!activeRemoteId) {
            return;
        }
        let cancelled = false;
        sessionApi.findSession(activeRemoteId).then(view => {
            if (cancelled) return;
            applyModelState(view.modelId ?? null, view.modelName ?? null, view.reasoningEffort || "default");
            if (view.agentId !== null) {
                setSelectedAgentId(view.agentId);
            }
        }).catch(() => undefined);
        return () => {
            cancelled = true;
        };
    }, [activeRemoteId, applyModelState, sessionApi]);

    const configSaveChainRef = useRef<Promise<void>>(Promise.resolve());

    const saveSessionConfigViaQueue = useCallback((
        sessionId: string,
        input: Partial<SessionUpdateInput>,
    ): Promise<SessionView> => {
        const task = configSaveChainRef.current.then(async () => {
            const saved = await sessionApi.updateSession(sessionId, input);
            if (saved.modelId !== undefined || input.modelId !== undefined) {
                applyModelState(
                    saved.modelId ?? null,
                    saved.modelName ?? null,
                    saved.reasoningEffort || "default",
                );
            }
            if (saved.agentId !== null) {
                setSelectedAgentId(saved.agentId);
            }
            return saved;
        });
        configSaveChainRef.current = task.then(() => undefined, () => undefined);
        return task;
    }, [applyModelState, sessionApi]);

    const applyModelSettings = useCallback((patch: {
        modelId?: number | null;
        modelName?: string | null;
        reasoningEffort?: string;
    }) => {
        const current = modelSettingsRef.current;
        const nextModelId = patch.modelId !== undefined ? patch.modelId : current.modelId;
        const nextModelName = patch.modelId !== undefined
            ? (patch.modelId === null ? null : patch.modelName ?? current.modelName)
            : patch.modelName !== undefined ? patch.modelName : current.modelName;
        const nextEffort = patch.reasoningEffort !== undefined ? patch.reasoningEffort : current.reasoningEffort;
        applyModelState(nextModelId, nextModelName, nextEffort);
        if (!activeRemoteId) {
            return;
        }
        const input: Partial<SessionUpdateInput> = {};
        if (patch.modelId !== undefined) {
            input.modelId = patch.modelId;
            input.modelName = patch.modelId === null ? null : nextModelName;
        } else if (patch.modelName !== undefined) {
            input.modelName = patch.modelName;
        }
        if (patch.reasoningEffort !== undefined) {
            input.reasoningEffort = patch.reasoningEffort;
        }
        if (Object.keys(input).length === 0) {
            return;
        }
        void saveSessionConfigViaQueue(activeRemoteId, input).catch(async cause => {
            onErrorChange(cause instanceof Error ? cause.message : String(cause));
            try {
                const actual = await sessionApi.findSession(activeRemoteId);
                applyModelState(actual.modelId ?? null, actual.modelName ?? null,
                    actual.reasoningEffort || "default");
            } catch {
            }
        });
    }, [activeRemoteId, applyModelState, saveSessionConfigViaQueue, sessionApi, onErrorChange]);

    const handleComposerAgentChange = useCallback((nextAgentId: number) => {
        setSelectedAgentId(nextAgentId);
        if (!activeRemoteId) {
            return;
        }
        void saveSessionConfigViaQueue(activeRemoteId, {agentId: nextAgentId}).catch(cause => {
            onErrorChange(cause instanceof Error ? cause.message : String(cause));
        });
    }, [activeRemoteId, saveSessionConfigViaQueue, onErrorChange]);

    const handleCreate = useCallback(() => {
        aui.threads.switchToNewThread();
        setSidebarOpen(false);
    }, [aui]);

    const selectAgent = useCallback((id: number) => {
        setSelectedAgentId(id);
        aui.threads.switchToNewThread();
        setSidebarOpen(false);
    }, [aui]);

    const handleBranch = useCallback(async (messageId: string) => {
        try {
            const created = await activeSdk.branchFromMessage(messageId);
            await aui.threads.reload();
            aui.threads.switchToThread(created.id);
            onErrorChange("");
        } catch (cause) {
            onErrorChange(cause instanceof Error ? cause.message : String(cause));
        }
    }, [activeSdk, aui, onErrorChange]);

    const handleRewind = useCallback(async (messageId: string) => {
        try {
            await activeSdk.rewindToMessage(messageId);
            onErrorChange("");
        } catch (cause) {
            onErrorChange(cause instanceof Error ? cause.message : String(cause));
            throw cause;
        }
    }, [activeSdk, onErrorChange]);

    const handleSubmitFollowUp = useCallback(async (
        mode: "queue" | "steer",
        first: boolean,
        text: string,
        rawAttachments: Attachment[],
    ) => {
        try {
            const sessionId = activeRemoteId ?? activeSdk.getSnapshot().sessionId;
            if (!sessionId) {
                throw new Error("当前会话尚未初始化");
            }
            const sent = [];
            for (const item of rawAttachments) {
                sent.push(await attachmentAdapter.send(
                    item as Parameters<typeof attachmentAdapter.send>[0]));
            }
            const fileIds = sent.map(item => item.id);
            const customIds = sent.flatMap(item => readAttachmentModelMeta(item, item.id).modelFileIds);
            const hasDerived = customIds.length !== fileIds.length
                || customIds.some((id, idx) => id !== fileIds[idx]);
            await activeSdk.queueOrSteer(
                sessionId,
                text,
                fileIds,
                hasDerived ? customIds : undefined,
                mode,
                first,
            );
        } catch (cause) {
            onErrorChange(cause instanceof Error ? cause.message : String(cause));
            throw cause;
        }
    }, [activeRemoteId, activeSdk, attachmentAdapter, onErrorChange]);

    const handleAgentsChanged = useCallback(async () => {
        await loadConfig();
    }, [loadConfig]);

    const handleModelsChanged = useCallback(async () => {
        await loadConfig();
        try {
            await fetchCatalog(true);
        } catch {
        }
    }, [fetchCatalog, loadConfig]);

    const handleSessionConfigSaved = (saved: {
        agentId: number | null;
        toolConfirmations: Record<string, boolean>;
        modelId: number | null;
        modelName: string | null;
        reasoningEffort: string;
        permissionRules?: PermissionRuleInput[];
    }) => {
        applyModelState(saved.modelId ?? null, saved.modelName ?? null,
            saved.reasoningEffort || "default");
        if (!activeRemoteId) {
            setDraftConfirmations(saved.toolConfirmations ?? null);
            setDraftPermissionRules(saved.permissionRules ?? null);
        }
        if (saved.agentId !== null) {
            setSelectedAgentId(saved.agentId);
        }
    };

    const currentAgent = agents.find(agent => agent.id === selectedAgentId)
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

    const statusLabel = activeSnapshot.reconnecting
        ? "恢复消息中"
        : activeSnapshot.channelState !== "connected"
            ? (activeSnapshot.channelState === "offline" ? "网络已断开" : "连接已断开")
            : activeSnapshot.running ? "运行中" : null;

    const dialogSession = activeRemoteId
        ? {
            id: activeRemoteId,
            title: activeTitle,
            agentId: selectedAgentId,
            createdAt: "",
            expiresAt: null,
        }
        : null;

    return (
        <>
            <div className="app-shell flex overflow-hidden bg-[var(--bg-deep)] text-[var(--fg)] md:p-2">
                <SessionSidebar
                    agent={currentAgent}
                    agents={agents}
                    open={sidebarOpen}
                    onClose={() => setSidebarOpen(false)}
                    onCreate={handleCreate}
                    onDeleteRequest={target => setDeleteTarget(target)}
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
                                onClick={() => setSidebarOpen(true)}
                            >
                                <MenuIcon className="h-4 w-4"/>
                            </button>

                            <div className="min-w-0 flex-1">
                                <div className="flex items-center gap-2">
                                    <h1 className="truncate text-[15px] font-medium tracking-tight text-[var(--fg)] md:text-[13px]">
                                        {activeTitle}
                                    </h1>
                                    {statusLabel && (
                                        <span className="inline-flex shrink-0 items-center gap-1.5 rounded-full border border-[var(--border)] bg-[var(--bg-deep)] px-1.5 py-0.5 text-[10px] text-[var(--fg-muted)]">
                                            <span className={`h-1.5 w-1.5 rounded-full ${activeSnapshot.running || activeSnapshot.reconnecting ? "animate-pulse bg-[var(--fg)]" : "bg-[var(--warning)]"}`}/>
                                            {statusLabel}
                                        </span>
                                    )}
                                </div>
                                <div className="hidden truncate text-[11px] leading-4 text-[var(--fg-muted)] sm:block">
                                    {activeRemoteId ? `会话 ${activeRemoteId.slice(0, 8)}` : "开始一个新的对话"}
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
                        <div className="flex items-center gap-2 px-3.5 pb-2 text-[11px] text-[var(--fg-muted)] md:px-4">
                            <span className="shrink-0">工作区</span>
                            {!activeRemoteId ? (
                                <select
                                    aria-label="选择工作区"
                                    className="max-w-[240px] truncate rounded-[6px] border border-[var(--border)] bg-[var(--bg-surface)] px-2 py-1 text-[11px] text-[var(--fg)] outline-none"
                                    value={selectedWorkspaceId ?? ""}
                                    onChange={event => setSelectedWorkspaceId(event.target.value || null)}
                                >
                                    {(workspaceCatalog?.items ?? []).map(item => (
                                        <option key={item.id} value={item.id}>
                                            {item.name}{item.type === "ssh" ? "（SSH）" : ""}
                                        </option>
                                    ))}
                                    {!workspaceCatalog && <option value="">默认本地工作区</option>}
                                </select>
                            ) : (
                                <span aria-label="当前工作区" className="max-w-[260px] truncate rounded-[6px] border border-[var(--border)] bg-[var(--bg-deep)] px-2 py-0.5 text-[11px] text-[var(--fg)]">
                                    {activeWorkspace?.name ?? "…"}
                                </span>
                            )}
                        </div>
                    </div>

                    <ChatThread
                        sdk={activeSdk}
                        agent={currentAgent}
                        agents={agents}
                        onAgentChange={handleComposerAgentChange}
                        error={error}
                        onDismissError={() => onErrorChange("")}
                        onBranch={messageId => void handleBranch(messageId)}
                        onRewind={handleRewind}
                        models={models}
                        catalog={catalogGroups}
                        defaultModelId={currentAgent?.modelId ?? null}
                        modelId={selectedModelId}
                        modelName={selectedModelName}
                        modelLabel={sessionModelLabel}
                        onModelChange={(modelId, modelName) => applyModelSettings({modelId, modelName})}
                        fetchCatalog={fetchCatalog}
                        reasoningEffort={reasoningEffort}
                        onReasoningChange={effort => applyModelSettings({reasoningEffort: effort})}
                        onSubmitFollowUp={handleSubmitFollowUp}
                    />
                </main>
            </div>
            <ConfigDialog
                open={configOpen}
                api={configApi}
                settingsApi={settingsApi}
                workspaceApi={workspaceApi}
                fileApi={fileApi}
                agents={agents}
                models={models}
                onClose={() => setConfigOpen(false)}
                onAgentsChanged={handleAgentsChanged}
                onModelsChanged={handleModelsChanged}
            />
            <SessionConfigDialog
                open={sessionConfigOpen}
                session={dialogSession}
                agents={agents}
                models={models}
                configApi={configApi}
                sessionApi={sessionApi}
                settingsApi={settingsApi}
                initialAgentId={selectedAgentId}
                initialModelId={selectedModelId}
                initialModelName={selectedModelName}
                initialReasoningEffort={reasoningEffort}
                initialToolConfirmations={draftConfirmations}
                initialPermissionRules={draftPermissionRules}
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
                onConfirm={() => {
                    const target = deleteTarget;
                    setDeleteTarget(null);
                    if (target) {
                        aui.threads.item({id: target.id}).delete();
                    }
                }}
                onCancel={() => setDeleteTarget(null)}
            />
        </>
    );
}

