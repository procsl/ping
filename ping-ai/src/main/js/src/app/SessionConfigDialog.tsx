import { useEffect, useState } from "react";
import { createPortal } from "react-dom";
import type {
    AgentConfigView,
    ConfigApi,
    ModelConfigView,
    SessionApi,
    SessionConfigView,
    SessionView,
    ToolConfigView,
} from "../sdk";
import AgentAvatar from "./AgentAvatar";
import { CloseIcon, SettingsIcon } from "./icons";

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
    onSaved: (agentId: number | null,
              toolConfirmations: Record<string, boolean>,
              modelId: number | null,
              reasoningEffort: string) => void;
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
    onSaved,
}: Props) {
    const [loading, setLoading] = useState(false);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState("");
    const [tools, setTools] = useState<ToolConfigView[]>([]);
    const [confirmations, setConfirmations] = useState<Record<string, boolean>>({});
    const [selectedAgentId, setSelectedAgentId] = useState<number | null>(null);
    const [modelId, setModelId] = useState<number | null>(null);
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
            let sessionConfig: SessionConfigView | null = null;
            if (sessionId) {
                sessionConfig = await sessionApi.findSessionConfig(sessionId);
            }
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

    useEffect(() => {
        if (!open) {
            return;
        }
        const handleKeyDown = (event: KeyboardEvent) => {
            if (event.key === "Escape" && !saving) {
                onClose();
            }
        };
        document.addEventListener("keydown", handleKeyDown);
        return () => document.removeEventListener("keydown", handleKeyDown);
    }, [onClose, open, saving]);

    if (!open) {
        return null;
    }

    const modelName = (id: number | null): string => {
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
            if (sessionId && session) {
                const saved = await sessionApi.updateSessionConfig(sessionId, {
                    agentId: selectedAgentId,
                    modelId,
                    reasoningEffort,
                    toolConfirmations: normalized,
                });
                onSaved(saved.agentId, saved.toolConfirmations,
                    saved.modelId ?? modelId, saved.reasoningEffort ?? reasoningEffort);
            } else {
                onSaved(selectedAgentId, normalized, modelId, reasoningEffort);
            }
            onClose();
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
        }
    };

    return createPortal(
        <div
            className="fixed inset-0 z-50 flex items-end justify-center bg-[var(--overlay-bg)] backdrop-blur-[2px] sm:items-center sm:p-4"
            role="dialog"
            aria-modal="true"
            aria-label={session ? "会话配置" : "新会话配置"}
            onClick={event => {
                if (event.target === event.currentTarget) {
                    onClose();
                }
            }}
        >
            <div className="flex max-h-[88vh] w-full max-w-[560px] flex-col overflow-hidden rounded-t-[16px] border border-[var(--border)] bg-[var(--bg-surface)] shadow-[var(--shadow)] sm:max-h-[82vh] sm:rounded-[12px]">
                <header className="flex shrink-0 items-center gap-2.5 border-b border-[var(--border)] px-4 py-3.5 sm:px-5">
                    <span className="flex h-8 w-8 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]">
                        <SettingsIcon className="h-4 w-4"/>
                    </span>
                    <div className="min-w-0 flex-1">
                        <h2 className="text-[14px] font-medium leading-5 text-[var(--fg)]">
                            {session ? "会话配置" : "新会话配置"}
                        </h2>
                        <div className="truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                            {session
                                ? `${session.title || "新会话"} · ${session.id.slice(0, 8)}`
                                : "保存后将应用到新建会话"}
                        </div>
                    </div>
                    <button
                        type="button"
                        aria-label="关闭会话配置"
                        onClick={onClose}
                        className="flex h-10 w-10 items-center justify-center rounded-[8px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95 sm:h-8 sm:w-8"
                    >
                        <CloseIcon className="h-4 w-4"/>
                    </button>
                </header>

                <div className="min-h-0 flex-1 overflow-y-auto px-4 py-4 sm:px-5">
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
                                    <div className="rounded-[10px] border border-dashed border-[var(--border)] px-3 py-6 text-center text-[12px] text-[var(--fg-muted)]">
                                        还没有 Agent，请先在全局配置中创建
                                    </div>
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
                                                                <span className="rounded-[4px] border border-[var(--border)] px-1.5 py-0.5 text-[10px] leading-none text-[var(--fg-muted)]">
                                                                    默认
                                                                </span>
                                                            )}
                                                        </span>
                                                        <span className="mt-1 block truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                                                            {modelName(agent.modelId)}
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
                                    <div className="rounded-[10px] border border-dashed border-[var(--border)] px-3 py-6 text-center text-[12px] text-[var(--fg-muted)]">
                                        暂无可用工具
                                    </div>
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
                                                    <div className="flex shrink-0 flex-col items-end gap-1">
                                                        <button
                                                            type="button"
                                                            role="switch"
                                                            aria-checked={checked}
                                                            aria-label={`${tool.name} 调用前确认`}
                                                            onClick={() => toggleTool(tool.name)}
                                                            className={`relative h-6 w-11 shrink-0 rounded-full border transition-colors duration-150 ${
                                                                checked
                                                                    ? "border-transparent bg-[var(--contrast-bg)]"
                                                                    : "border-[var(--border)] bg-[var(--fill)]"
                                                            }`}
                                                        >
                                                            <span className={`absolute left-1 top-1 h-4 w-4 rounded-full bg-[var(--bg-surface)] shadow-sm transition-transform duration-150 ${
                                                                checked
                                                                    ? "translate-x-5"
                                                                    : "translate-x-0"
                                                            }`}/>
                                                        </button>
                                                        <span className="text-[10px] text-[var(--fg-muted)]">
                                                            {checked ? "调用前确认" : "自动同意"}
                                                        </span>
                                                    </div>
                                                </div>
                                            );
                                        })}
                                    </div>
                                )}
                            </section>
                        </div>
                    )}
                </div>

                <footer className="flex shrink-0 items-center justify-end gap-2 border-t border-[var(--border)] bg-[var(--bg-deep)] px-4 py-3 sm:px-5">
                    <button
                        type="button"
                        onClick={onClose}
                        className="inline-flex h-10 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-4 text-[13px] font-medium text-[var(--fg)] transition-colors hover:bg-[var(--fill-soft)] active:scale-[0.99] sm:h-8 sm:text-[12px]"
                    >
                        取消
                    </button>
                    <button
                        type="button"
                        onClick={() => void save()}
                        disabled={loading || saving || agents.length === 0}
                        className="inline-flex h-10 items-center justify-center rounded-[8px] bg-[var(--contrast-bg)] px-4 text-[13px] font-medium text-[var(--contrast-fg)] transition-opacity hover:opacity-85 active:scale-[0.99] disabled:opacity-50 sm:h-8 sm:text-[12px]"
                    >
                        {saving ? "保存中..." : "保存"}
                    </button>
                </footer>
            </div>
        </div>,
        document.body,
    );
}

function SectionTitle({title}: {title: string}) {
    return (
        <h3 className="mb-2 text-[12px] font-medium text-[var(--fg)]">
            {title}
        </h3>
    );
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
