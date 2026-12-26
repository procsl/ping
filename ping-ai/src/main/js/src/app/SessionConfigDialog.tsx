import { useEffect, useState } from "react";
import type {
    AgentConfigView,
    ConfigApi,
    ModelConfigView,
    SessionApi,
    SessionUpdateInput,
    SessionView,
    ToolConfigView,
} from "../sdk";
import AgentAvatar from "./AgentAvatar";
import { SettingsIcon } from "./icons";
import { Button, Badge, Dialog, EmptyHint, SectionTitle, Switch } from "./ui";

type Props = {
    open: boolean;
    session: SessionView | null;
    agents: AgentConfigView[];
    models: ModelConfigView[];
    configApi: ConfigApi;
    sessionApi: SessionApi;
    initialAgentId: number | null;
    initialToolConfirmations: Record<string, boolean> | null;
    onClose: () => void;
    onSaveConfig?: (sessionId: string, input: Partial<SessionUpdateInput>) => Promise<SessionView>;
    onSaved: (saved: {
        agentId: number | null;
        toolConfirmations: Record<string, boolean>;
        modelId: number | null;
        modelName: string | null;
        reasoningEffort: string;
    }) => void;
};

export default function SessionConfigDialog({
    open,
    session,
    agents,
    models,
    configApi,
    sessionApi,
    initialAgentId,
    initialToolConfirmations,
    onClose,
    onSaveConfig,
    onSaved,
}: Props) {
    const [loading, setLoading] = useState(false);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState("");
    const [tools, setTools] = useState<ToolConfigView[]>([]);
    const [confirmations, setConfirmations] = useState<Record<string, boolean>>({});
    const [selectedAgentId, setSelectedAgentId] = useState<number | null>(null);
    const [modelId, setModelId] = useState<number | null>(null);
    const [modelName, setModelName] = useState<string | null>(null);
    const [reasoningEffort, setReasoningEffort] = useState("default");

    const sessionId = session?.id ?? null;

    useEffect(() => {
        if (!open) {
            return;
        }
        let cancelled = false;
        setError("");
        setSaving(false);
        setLoading(true);
        setTools([]);
        setConfirmations({});
        const load = async () => {
            const toolList = await configApi.findTools();
            const sessionConfig = sessionId ? await sessionApi.findSession(sessionId) : null;
            if (cancelled) {
                return;
            }
            setTools(toolList);
            const preferredAgentId = sessionConfig
                ? sessionConfig.agentId
                : initialAgentId;
            const fallbackAgent = agents.find(agent => agent.defaultAgent) ?? agents[0] ?? null;
            setSelectedAgentId(preferredAgentId ?? fallbackAgent?.id ?? null);
            setModelId(sessionConfig?.modelId ?? null);
            setModelName(sessionConfig?.modelName ?? null);
            setReasoningEffort(sessionConfig?.reasoningEffort ?? "default");
            const next: Record<string, boolean> = {};
            for (const tool of toolList) {
                const fromSession = sessionConfig?.toolConfirmations?.[tool.name];
                const fromDraft = initialToolConfirmations?.[tool.name];
                next[tool.name] = fromSession ?? fromDraft ?? tool.requiresConfirmation;
            }
            setConfirmations(next);
            setLoading(false);
        };
        void load().catch(cause => {
            if (!cancelled) {
                setError(messageOf(cause));
                setLoading(false);
            }
        });
        return () => {
            cancelled = true;
        };
    }, [open, sessionId, configApi, sessionApi, initialAgentId,
        initialToolConfirmations, agents]);


    const modelLabelOf = (id: number | null): string => {
        if (id === null) {
            return "系统默认模型";
        }
        return models.find(model => model.id === id)?.name ?? "系统默认模型";
    };

    const toggleTool = (name: string) => {
        setConfirmations(current => ({
            ...current,
            [name]: !current[name],
        }));
    };

    const save = async () => {
        if (saving || loading) {
            return;
        }
        setSaving(true);
        setError("");
        const normalized: Record<string, boolean> = {};
        for (const tool of tools) {
            normalized[tool.name] = confirmations[tool.name] ?? tool.requiresConfirmation;
        }
        try {
            const input = {
                agentId: selectedAgentId,
                modelId,
                modelName,
                reasoningEffort,
                toolConfirmations: normalized,
            };
            if (sessionId) {
                const saved = onSaveConfig
                    ? await onSaveConfig(sessionId, input)
                    : await sessionApi.updateSession(sessionId, input);
                onSaved({
                    agentId: saved.agentId,
                    toolConfirmations: saved.toolConfirmations ?? normalized,
                    modelId: saved.modelId ?? null,
                    modelName: saved.modelName ?? null,
                    reasoningEffort: saved.reasoningEffort || "default",
                });
            } else {
                onSaved({
                    agentId: selectedAgentId,
                    modelId,
                    modelName,
                    reasoningEffort,
                    toolConfirmations: normalized,
                });
            }
            onClose();
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
        }
    };

    return (
        <Dialog
            open={open}
            title={session ? "会话配置" : "新会话配置"}
            subtitle={session
                ? `${session.title || "新会话"} · ${session.id.slice(0, 8)}`
                : "保存后将应用到新建会话"}
            icon={<SettingsIcon className="h-4 w-4"/>}
            ariaLabel={session ? "会话配置" : "新会话配置"}
            busy={saving}
            footer={(
                <>
                    <Button variant="secondary" onClick={onClose}>
                        取消
                    </Button>
                    <Button
                        variant="primary"
                        onClick={() => void save()}
                        disabled={loading || saving || agents.length === 0}
                    >
                        {saving ? "保存中..." : "保存"}
                    </Button>
                </>
            )}
            onClose={onClose}
        >
                    {loading ? (
                        <div className="py-12 text-center text-[12px] text-[var(--fg-muted)]">
                            加载中...
                        </div>
                    ) : (
                        <div className="space-y-5">
                            {error && (
                                <div className="rounded-[8px] border border-[var(--danger-border)] bg-[var(--danger-bg)] px-3 py-2.5 text-[12px] leading-5 text-[var(--danger-fg)]">
                                    {error}
                                </div>
                            )}

                            <section>
                                <SectionTitle title="Agent"/>
                                {agents.length === 0 ? (
                                    <EmptyHint text="还没有 Agent，请先在全局配置中创建"/>
                                ) : (
                                    <div className="space-y-2">
                                        {agents.map(agent => {
                                            const selected = agent.id === selectedAgentId;
                                            return (
                                                <button
                                                    key={agent.id}
                                                    type="button"
                                                    onClick={() => setSelectedAgentId(agent.id)}
                                                    className={`flex w-full items-center gap-3 rounded-[10px] border p-3 text-left transition-colors ${
                                                        selected
                                                            ? "border-[var(--ring)] bg-[var(--fill-soft)]"
                                                            : "border-[var(--border)] bg-[var(--bg-deep)] hover:bg-[var(--fill-soft)]"
                                                    }`}
                                                >
                                                    <span className="flex h-9 w-9 shrink-0 items-center justify-center overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg-muted)]">
                                                        <AgentAvatar agent={agent} iconClassName="h-4 w-4"/>
                                                    </span>
                                                    <span className="min-w-0 flex-1">
                                                        <span className="flex flex-wrap items-center gap-1.5">
                                                            <span className="truncate text-[12px] font-medium text-[var(--fg)]">
                                                                {agent.name}
                                                            </span>
                                                            {agent.defaultAgent && (
                                                                <Badge>默认</Badge>
                                                            )}
                                                        </span>
                                                        <span className="mt-1 block truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                                                            {modelLabelOf(agent.modelId)}
                                                        </span>
                                                    </span>
                                                    <span className={`flex h-4 w-4 shrink-0 items-center justify-center rounded-full border ${
                                                        selected
                                                            ? "border-[var(--contrast-bg)]"
                                                            : "border-[var(--border)]"
                                                    }`}>
                                                        {selected && (
                                                            <span className="h-2 w-2 rounded-full bg-[var(--contrast-bg)]"/>
                                                        )}
                                                    </span>
                                                </button>
                                            );
                                        })}
                                    </div>
                                )}
                            </section>

                            <section>
                                <SectionTitle title="工具确认"/>
                                <div className="mb-2 text-[11px] leading-4 text-[var(--fg-muted)]">
                                    按工具设置调用前是否需要确认；关闭后该工具自动同意执行。
                                </div>
                                {tools.length === 0 ? (
                                    <EmptyHint text="暂无可用工具"/>
                                ) : (
                                    <div className="space-y-2">
                                        {tools.map(tool => {
                                            const checked = confirmations[tool.name]
                                                ?? tool.requiresConfirmation;
                                            return (
                                                <div
                                                    key={tool.name}
                                                    className="flex items-center gap-3 rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] p-3"
                                                >
                                                    <div className="min-w-0 flex-1">
                                                        <div className="truncate font-mono text-[12px] font-medium text-[var(--fg)]">
                                                            {tool.name}
                                                        </div>
                                                        {tool.description && (
                                                            <div className="mt-1 text-[11px] leading-4 text-[var(--fg-muted)]">
                                                                {tool.description}
                                                            </div>
                                                        )}
                                                    </div>
                                                    <Switch checked={checked} onChange={() => toggleTool(tool.name)} ariaLabel={`${tool.name} 调用前确认`} label/>
                                                </div>
                                            );
                                        })}
                                    </div>
                                )}
                            </section>
                        </div>
                    )}
        </Dialog>
    );
}


function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
