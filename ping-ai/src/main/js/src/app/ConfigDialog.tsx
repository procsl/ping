import { useEffect, useState } from "react";
import type { FormEvent, ReactNode } from "react";
import { createPortal } from "react-dom";
import type {
    AgentConfigInput,
    AgentConfigView,
    ConfigApi,
    ModelConfigInput,
    ModelConfigView,
    ProviderModelView,
    ToolConfigView,
} from "../sdk";
import ConfirmDialog from "./ConfirmDialog";
import { CloseIcon, PlusIcon, SettingsIcon, TrashIcon } from "./icons";
import AgentAvatar from "./AgentAvatar";
import SearchableModelSelect from "./SearchableModelSelect";

type Props = {
    open: boolean;
    api: ConfigApi;
    agents: AgentConfigView[];
    models: ModelConfigView[];
    onClose: () => void;
    onReload: () => Promise<void>;
};

type Tab = "agents" | "models" | "tools";

type AgentDraft = {
    name: string;
    avatar: string;
    systemPrompt: string;
    modelId: string;
    defaultAgent: boolean;
};

type ModelDraft = {
    name: string;
    baseUrl: string;
    model: string;
    temperature: string;
    apiKey: string;
};

type DeleteTarget = {
    type: Tab;
    id: number;
    name: string;
};

const EMPTY_AGENT: AgentDraft = {
    name: "",
    avatar: "",
    systemPrompt: "",
    modelId: "",
    defaultAgent: false,
};

const EMPTY_MODEL: ModelDraft = {
    name: "",
    baseUrl: "",
    model: "",
    temperature: "",
    apiKey: "",
};

const INPUT_CLASS = "h-10 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-3 text-base text-[var(--fg)] outline-none transition-colors placeholder:text-[var(--fg-faint)] focus:border-[var(--ring)] sm:h-8 sm:text-[12px]";
const LABEL_CLASS = "mb-1.5 block text-[11px] font-medium text-[var(--fg-muted)]";
const PRIMARY_BUTTON = "inline-flex h-10 items-center justify-center rounded-[8px] bg-[var(--contrast-bg)] px-4 text-[13px] font-medium text-[var(--contrast-fg)] transition-opacity hover:opacity-85 active:scale-[0.99] disabled:opacity-50 sm:h-8 sm:text-[12px]";
const SECONDARY_BUTTON = "inline-flex h-10 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[13px] font-medium text-[var(--fg)] transition-colors hover:bg-[var(--fill-soft)] active:scale-[0.99] sm:h-8 sm:text-[12px]";

export default function ConfigDialog({
    open,
    api,
    agents,
    models,
    onClose,
    onReload,
}: Props) {
    const [tab, setTab] = useState<Tab>("agents");
    const [editingAgentId, setEditingAgentId] = useState<number | "new" | null>(null);
    const [agentDraft, setAgentDraft] = useState<AgentDraft>(EMPTY_AGENT);
    const [editingModelId, setEditingModelId] = useState<number | "new" | null>(null);
    const [modelDraft, setModelDraft] = useState<ModelDraft>(EMPTY_MODEL);
    const [providerModels, setProviderModels] = useState<ProviderModelView[]>([]);
    const [loadingModels, setLoadingModels] = useState(false);
    const [toolConfigs, setToolConfigs] = useState<ToolConfigView[]>([]);
    const [savingTools, setSavingTools] = useState(false);
    const [deleteTarget, setDeleteTarget] = useState<DeleteTarget | null>(null);
    const [error, setError] = useState("");
    const [saving, setSaving] = useState(false);

    useEffect(() => {
        if (!open) {
            return;
        }
        setError("");
        setEditingAgentId(null);
        setEditingModelId(null);
        setProviderModels([]);
        setLoadingModels(false);
        setToolConfigs([]);
        setSavingTools(false);
        setDeleteTarget(null);
        setSaving(false);
    }, [open]);

    useEffect(() => {
        if (!open) {
            return;
        }
        let cancelled = false;
        void api.findTools()
            .then(list => {
                if (!cancelled) {
                    setToolConfigs(list);
                }
            })
            .catch(cause => {
                if (!cancelled) {
                    setError(messageOf(cause));
                }
            });
        return () => {
            cancelled = true;
        };
    }, [api, open]);

    useEffect(() => {
        if (!open) {
            return;
        }
        const handleKeyDown = (event: KeyboardEvent) => {
            if (event.key === "Escape" && deleteTarget === null) {
                onClose();
            }
        };
        document.addEventListener("keydown", handleKeyDown);
        return () => document.removeEventListener("keydown", handleKeyDown);
    }, [deleteTarget, onClose, open]);

    if (!open) {
        return null;
    }

    const startCreateAgent = () => {
        setTab("agents");
        setEditingAgentId("new");
        setAgentDraft({
            ...EMPTY_AGENT,
            defaultAgent: agents.length === 0,
        });
        setError("");
    };

    const startEditAgent = (agent: AgentConfigView) => {
        setTab("agents");
        setEditingAgentId(agent.id);
        setAgentDraft({
            name: agent.name,
            avatar: agent.avatar,
            systemPrompt: agent.systemPrompt,
            modelId: agent.modelId === null ? "" : String(agent.modelId),
            defaultAgent: agent.defaultAgent,
        });
        setError("");
    };

    const submitAgent = async (event: FormEvent) => {
        event.preventDefault();
        if (saving) {
            return;
        }
        setSaving(true);
        setError("");
        try {
            const input: AgentConfigInput = {
                name: agentDraft.name.trim(),
                avatar: agentDraft.avatar.trim(),
                systemPrompt: agentDraft.systemPrompt,
                modelId: agentDraft.modelId === "" ? null : Number(agentDraft.modelId),
                defaultAgent: agentDraft.defaultAgent,
            };
            if (editingAgentId === "new") {
                await api.createAgent(input);
            } else if (typeof editingAgentId === "number") {
                await api.updateAgent(editingAgentId, input);
            }
            await onReload();
            setEditingAgentId(null);
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
        }
    };

    const loadProviderModels = async (baseUrl: string, apiKey: string,
                                      configId: number | null, silent = false) => {
        if (!baseUrl.trim()) {
            if (!silent) {
                setError("请先填写接口地址");
            }
            return;
        }
        setLoadingModels(true);
        if (!silent) {
            setError("");
        }
        try {
            const list = await api.fetchProviderModels({
                baseUrl: baseUrl.trim(),
                apiKey,
                configId,
            });
            setProviderModels(list);
            setModelDraft(current => {
                if (current.model && list.some(item => item.id === current.model)) {
                    return current;
                }
                return list.length > 0 ? {...current, model: list[0].id} : current;
            });
        } catch (cause) {
            setProviderModels([]);
            if (!silent) {
                setError(messageOf(cause));
            }
        } finally {
            setLoadingModels(false);
        }
    };

    const startCreateModel = () => {
        setTab("models");
        setEditingModelId("new");
        setModelDraft(EMPTY_MODEL);
        setProviderModels([]);
        setError("");
    };

    const startEditModel = (model: ModelConfigView) => {
        setTab("models");
        setEditingModelId(model.id);
        setModelDraft({
            name: model.name,
            baseUrl: model.baseUrl,
            model: model.model,
            temperature: model.temperature === null ? "" : String(model.temperature),
            apiKey: "",
        });
        setProviderModels([]);
        setError("");
        void loadProviderModels(model.baseUrl, "", model.id, true);
    };

    const submitModel = async (event: FormEvent) => {
        event.preventDefault();
        if (saving) {
            return;
        }
        setSaving(true);
        setError("");
        try {
            const temperatureText = modelDraft.temperature.trim();
            const input: ModelConfigInput = {
                name: modelDraft.name.trim(),
                baseUrl: modelDraft.baseUrl.trim(),
                model: modelDraft.model.trim(),
                apiKey: modelDraft.apiKey,
                temperature: temperatureText === "" ? null : Number(temperatureText),
            };
            if (editingModelId === "new") {
                await api.createModel(input);
            } else if (typeof editingModelId === "number") {
                await api.updateModel(editingModelId, input);
            }
            await onReload();
            setEditingModelId(null);
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
        }
    };

    const toggleTool = async (tool: ToolConfigView) => {
        if (savingTools) {
            return;
        }
        const previous = toolConfigs;
        const next = toolConfigs.map(item => item.name === tool.name
            ? {...item, requiresConfirmation: !item.requiresConfirmation}
            : item);
        setToolConfigs(next);
        setError("");
        setSavingTools(true);
        try {
            const updated = await api.updateTools(
                Object.fromEntries(next.map(item => [item.name, item.requiresConfirmation])));
            setToolConfigs(updated);
        } catch (cause) {
            setToolConfigs(previous);
            setError(messageOf(cause));
        } finally {
            setSavingTools(false);
        }
    };

    const confirmDelete = async () => {
        const target = deleteTarget;
        setDeleteTarget(null);
        if (!target) {
            return;
        }
        setError("");
        try {
            if (target.type === "agents") {
                await api.deleteAgent(target.id);
                if (editingAgentId === target.id) {
                    setEditingAgentId(null);
                }
            } else {
                await api.deleteModel(target.id);
                if (editingModelId === target.id) {
                    setEditingModelId(null);
                }
            }
            await onReload();
        } catch (cause) {
            setError(messageOf(cause));
        }
    };

    const modelName = (id: number | null): string => {
        if (id === null) {
            return "系统默认模型";
        }
        return models.find(item => item.id === id)?.name ?? "系统默认模型";
    };

    const currentModel = typeof editingModelId === "number"
        ? models.find(item => item.id === editingModelId)
        : undefined;

    return createPortal(
        <>
            <div
                className="fixed inset-0 z-50 flex items-end justify-center bg-[var(--overlay-bg)] backdrop-blur-[2px] sm:items-center sm:p-4"
                role="dialog"
                aria-modal="true"
                aria-label="配置"
                onClick={event => {
                    if (event.target === event.currentTarget) {
                        onClose();
                    }
                }}
            >
                <div className="flex h-[88vh] w-full max-w-[760px] flex-col overflow-hidden rounded-t-[16px] border border-[var(--border)] bg-[var(--bg-surface)] shadow-[var(--shadow)] sm:h-[82vh] sm:rounded-[12px]">
                    <header className="flex shrink-0 items-center gap-2.5 border-b border-[var(--border)] px-4 py-3.5 sm:px-5">
                        <span className="flex h-8 w-8 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]">
                            <SettingsIcon className="h-4 w-4"/>
                        </span>
                        <div className="min-w-0 flex-1">
                            <h2 className="text-[14px] font-medium leading-5 text-[var(--fg)]">配置</h2>
                            <div className="truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                                模型与 Agent 设置
                            </div>
                        </div>
                        <button
                            type="button"
                            aria-label="关闭配置"
                            onClick={onClose}
                            className="flex h-10 w-10 items-center justify-center rounded-[8px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95 sm:h-8 sm:w-8"
                        >
                            <CloseIcon className="h-4 w-4"/>
                        </button>
                    </header>

                    <div className="flex shrink-0 gap-1 border-b border-[var(--border)] px-3 py-1.5 sm:px-4">
                        <TabButton active={tab === "agents"} onClick={() => setTab("agents")}>
                            Agent
                        </TabButton>
                        <TabButton active={tab === "models"} onClick={() => setTab("models")}>
                            模型
                        </TabButton>
                        <TabButton active={tab === "tools"} onClick={() => setTab("tools")}>
                            工具
                        </TabButton>
                    </div>

                    <div className="min-h-0 flex-1 overflow-y-auto px-4 py-4 sm:px-5">
                        {error && (
                            <div className="mb-3 rounded-[8px] border border-[var(--danger-border)] bg-[var(--danger-bg)] px-3 py-2.5 text-[12px] leading-5 text-[var(--danger-fg)]">
                                {error}
                            </div>
                        )}

                        {tab === "agents" && (
                            <div className="space-y-4">
                                <SectionHeader
                                    title="Agent 列表"
                                    actionLabel="新建 Agent"
                                    onAction={startCreateAgent}
                                />

                                {editingAgentId !== null && (
                                    <form
                                        onSubmit={event => void submitAgent(event)}
                                        className="rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] p-3.5 sm:p-4"
                                    >
                                        <div className="mb-3 flex items-center justify-between gap-2">
                                            <h3 className="text-[12px] font-medium text-[var(--fg)]">
                                                {editingAgentId === "new" ? "新建 Agent" : "编辑 Agent"}
                                            </h3>
                                            <button
                                                type="button"
                                                className="text-[11px] text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                                onClick={() => setEditingAgentId(null)}
                                            >
                                                取消
                                            </button>
                                        </div>
                                        <div className="grid gap-3 sm:grid-cols-2">
                                            <label>
                                                <span className={LABEL_CLASS}>名称</span>
                                                <input
                                                    className={INPUT_CLASS}
                                                    value={agentDraft.name}
                                                    onChange={event => setAgentDraft({
                                                        ...agentDraft,
                                                        name: event.target.value,
                                                    })}
                                                    placeholder="例如：代码助手"
                                                    required
                                                />
                                            </label>
                                            <label>
                                                <span className={LABEL_CLASS}>头像</span>
                                                <input
                                                    className={INPUT_CLASS}
                                                    value={agentDraft.avatar}
                                                    onChange={event => setAgentDraft({
                                                        ...agentDraft,
                                                        avatar: event.target.value,
                                                    })}
                                                    placeholder="图片 URL 或 Emoji"
                                                />
                                            </label>
                                            <label className="sm:col-span-2">
                                                <span className={LABEL_CLASS}>模型</span>
                                                <select
                                                    className={INPUT_CLASS}
                                                    value={agentDraft.modelId}
                                                    onChange={event => setAgentDraft({
                                                        ...agentDraft,
                                                        modelId: event.target.value,
                                                    })}
                                                >
                                                    <option value="">系统默认模型</option>
                                                    {models.map(model => (
                                                        <option key={model.id} value={model.id}>
                                                            {model.name} · {model.model}
                                                        </option>
                                                    ))}
                                                </select>
                                            </label>
                                            <label className="sm:col-span-2">
                                                <span className={LABEL_CLASS}>系统提示词</span>
                                                <textarea
                                                    className={`${INPUT_CLASS} min-h-[120px] resize-y py-2 leading-5`}
                                                    value={agentDraft.systemPrompt}
                                                    onChange={event => setAgentDraft({
                                                        ...agentDraft,
                                                        systemPrompt: event.target.value,
                                                    })}
                                                    placeholder="描述 Agent 的角色、语气和边界"
                                                />
                                            </label>
                                        </div>
                                        <label className="mt-3 flex items-center gap-2 text-[12px] text-[var(--fg)]">
                                            <input
                                                type="checkbox"
                                                checked={agentDraft.defaultAgent}
                                                onChange={event => setAgentDraft({
                                                    ...agentDraft,
                                                    defaultAgent: event.target.checked,
                                                })}
                                                className="h-4 w-4 accent-[var(--contrast-bg)]"
                                            />
                                            设为默认 Agent
                                        </label>
                                        <div className="mt-4 flex items-center justify-end gap-2">
                                            <button
                                                type="button"
                                                className={SECONDARY_BUTTON}
                                                onClick={() => setEditingAgentId(null)}
                                            >
                                                取消
                                            </button>
                                            <button
                                                type="submit"
                                                className={PRIMARY_BUTTON}
                                                disabled={saving}
                                            >
                                                {saving ? "保存中..." : "保存"}
                                            </button>
                                        </div>
                                    </form>
                                )}

                                {agents.length === 0 ? (
                                    <EmptyHint text="还没有 Agent，点击右上角新建一个。"/>
                                ) : (
                                    <div className="space-y-2">
                                        {agents.map(agent => (
                                            <div
                                                key={agent.id}
                                                className="flex items-center gap-3 rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] p-3"
                                            >
                                                <span className="flex h-9 w-9 shrink-0 items-center justify-center overflow-hidden rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg-muted)]">
                                                    <AgentAvatar agent={agent} iconClassName="h-4 w-4"/>
                                                </span>
                                                <div className="min-w-0 flex-1">
                                                    <div className="flex flex-wrap items-center gap-1.5">
                                                        <span className="truncate text-[12px] font-medium text-[var(--fg)]">
                                                            {agent.name}
                                                        </span>
                                                        {agent.defaultAgent && (
                                                            <span className="rounded-[4px] border border-[var(--border)] px-1.5 py-0.5 text-[10px] leading-none text-[var(--fg-muted)]">
                                                                默认
                                                            </span>
                                                        )}
                                                    </div>
                                                    <div className="mt-1 truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                                                        {modelName(agent.modelId)}
                                                    </div>
                                                    {agent.systemPrompt && (
                                                        <div className="mt-1 line-clamp-2 text-[11px] leading-4 text-[var(--fg-faint)]">
                                                            {agent.systemPrompt}
                                                        </div>
                                                    )}
                                                </div>
                                                <div className="flex shrink-0 items-center gap-1">
                                                    <button
                                                        type="button"
                                                        className={SECONDARY_BUTTON}
                                                        onClick={() => startEditAgent(agent)}
                                                    >
                                                        编辑
                                                    </button>
                                                    <button
                                                        type="button"
                                                        aria-label="删除 Agent"
                                                        className="flex h-10 w-10 items-center justify-center rounded-[8px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--danger-fg)] active:scale-95 sm:h-8 sm:w-8"
                                                        onClick={() => setDeleteTarget({
                                                            type: "agents",
                                                            id: agent.id,
                                                            name: agent.name,
                                                        })}
                                                    >
                                                        <TrashIcon className="h-3.5 w-3.5"/>
                                                    </button>
                                                </div>
                                            </div>
                                        ))}
                                    </div>
                                )}
                            </div>
                        )}

                        {tab === "models" && (
                            <div className="space-y-4">
                                <SectionHeader
                                    title="模型列表"
                                    actionLabel="新建模型"
                                    onAction={startCreateModel}
                                />

                                {editingModelId !== null && (
                                    <form
                                        onSubmit={event => void submitModel(event)}
                                        className="rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] p-3.5 sm:p-4"
                                    >
                                        <div className="mb-3 flex items-center justify-between gap-2">
                                            <h3 className="text-[12px] font-medium text-[var(--fg)]">
                                                {editingModelId === "new" ? "新建模型" : "编辑模型"}
                                            </h3>
                                            <button
                                                type="button"
                                                className="text-[11px] text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                                onClick={() => setEditingModelId(null)}
                                            >
                                                取消
                                            </button>
                                        </div>
                                        <div className="grid gap-3 sm:grid-cols-2">
                                            <label>
                                                <span className={LABEL_CLASS}>名称</span>
                                                <input
                                                    className={INPUT_CLASS}
                                                    value={modelDraft.name}
                                                    onChange={event => setModelDraft({
                                                        ...modelDraft,
                                                        name: event.target.value,
                                                    })}
                                                    placeholder="例如：混元"
                                                    required
                                                />
                                            </label>
                                            <label>
                                                <span className={LABEL_CLASS}>API Key</span>
                                                <input
                                                    className={INPUT_CLASS}
                                                    type="password"
                                                    value={modelDraft.apiKey}
                                                    onChange={event => setModelDraft({
                                                        ...modelDraft,
                                                        apiKey: event.target.value,
                                                    })}
                                                    placeholder={currentModel?.hasApiKey
                                                        ? `已配置 ${currentModel.apiKeyMasked}，留空保持不变`
                                                        : "可选"}
                                                />
                                            </label>
                                            <div className="sm:col-span-2">
                                                <span className={LABEL_CLASS}>接口地址</span>
                                                <div className="flex items-center gap-2">
                                                    <input
                                                        className={INPUT_CLASS}
                                                        value={modelDraft.baseUrl}
                                                        onChange={event => {
                                                            setModelDraft({
                                                                ...modelDraft,
                                                                baseUrl: event.target.value,
                                                            });
                                                            setProviderModels([]);
                                                        }}
                                                        placeholder="https://api.example.com 或 http://127.0.0.1:3425"
                                                        required
                                                    />
                                                    <button
                                                        type="button"
                                                        className={`${SECONDARY_BUTTON} shrink-0`}
                                                        disabled={loadingModels}
                                                        onClick={() => void loadProviderModels(
                                                            modelDraft.baseUrl,
                                                            modelDraft.apiKey,
                                                            typeof editingModelId === "number"
                                                                ? editingModelId : null,
                                                        )}
                                                    >
                                                        {loadingModels ? "拉取中..." : "拉取模型"}
                                                    </button>
                                                </div>
                                                {providerModels.length > 0 && (
                                                    <div className="mt-1.5 text-[10px] leading-4 text-[var(--fg-muted)]">
                                                        已拉取 {providerModels.length} 个模型
                                                    </div>
                                                )}
                                            </div>
                                            <div className="sm:col-span-2">
                                                <span className={LABEL_CLASS}>模型</span>
                                                <SearchableModelSelect
                                                    models={providerModels}
                                                    value={modelDraft.model}
                                                    onChange={id => setModelDraft({
                                                        ...modelDraft,
                                                        model: id,
                                                    })}
                                                />
                                            </div>
                                            <label>
                                                <span className={LABEL_CLASS}>温度（0-2，可选）</span>
                                                <input
                                                    className={INPUT_CLASS}
                                                    type="number"
                                                    min="0"
                                                    max="2"
                                                    step="0.1"
                                                    value={modelDraft.temperature}
                                                    onChange={event => setModelDraft({
                                                        ...modelDraft,
                                                        temperature: event.target.value,
                                                    })}
                                                    placeholder="默认"
                                                />
                                            </label>
                                        </div>
                                        <div className="mt-4 flex items-center justify-end gap-2">
                                            <button
                                                type="button"
                                                className={SECONDARY_BUTTON}
                                                onClick={() => setEditingModelId(null)}
                                            >
                                                取消
                                            </button>
                                            <button
                                                type="submit"
                                                className={PRIMARY_BUTTON}
                                                disabled={saving || !modelDraft.model.trim()}
                                            >
                                                {saving ? "保存中..." : "保存"}
                                            </button>
                                        </div>
                                    </form>
                                )}

                                {models.length === 0 ? (
                                    <EmptyHint text="还没有模型配置，不配置时使用系统默认模型。"/>
                                ) : (
                                    <div className="space-y-2">
                                        {models.map(model => (
                                            <div
                                                key={model.id}
                                                className="flex items-center gap-3 rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] p-3"
                                            >
                                                <div className="min-w-0 flex-1">
                                                    <div className="flex flex-wrap items-center gap-1.5">
                                                        <span className="truncate text-[12px] font-medium text-[var(--fg)]">
                                                            {model.name}
                                                        </span>
                                                        <span className="rounded-[4px] border border-[var(--border)] px-1.5 py-0.5 text-[10px] leading-none text-[var(--fg-muted)]">
                                                            {model.model}
                                                        </span>
                                                    </div>
                                                    <div className="mt-1 truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                                                        {model.baseUrl}
                                                    </div>
                                                    <div className="mt-1 text-[10px] leading-4 text-[var(--fg-faint)]">
                                                        {model.hasApiKey ? `Key ${model.apiKeyMasked}` : "无 API Key"}
                                                        {model.temperature === null ? "" : ` · 温度 ${model.temperature}`}
                                                    </div>
                                                </div>
                                                <div className="flex shrink-0 items-center gap-1">
                                                    <button
                                                        type="button"
                                                        className={SECONDARY_BUTTON}
                                                        onClick={() => startEditModel(model)}
                                                    >
                                                        编辑
                                                    </button>
                                                    <button
                                                        type="button"
                                                        aria-label="删除模型"
                                                        className="flex h-10 w-10 items-center justify-center rounded-[8px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--danger-fg)] active:scale-95 sm:h-8 sm:w-8"
                                                        onClick={() => setDeleteTarget({
                                                            type: "models",
                                                            id: model.id,
                                                            name: model.name,
                                                        })}
                                                    >
                                                        <TrashIcon className="h-3.5 w-3.5"/>
                                                    </button>
                                                </div>
                                            </div>
                                        ))}
                                    </div>
                                )}
                            </div>
                        )}

                        {tab === "tools" && (
                            <div className="space-y-4">
                                <div className="rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] px-3.5 py-3 text-[11px] leading-4 text-[var(--fg-muted)]">
                                    按工具设置调用前是否需要确认；关闭后该工具会自动同意执行。
                                </div>
                                {toolConfigs.length === 0 ? (
                                    <EmptyHint text="暂无可用工具"/>
                                ) : (
                                    <div className="space-y-2">
                                        {toolConfigs.map(tool => (
                                            <div
                                                key={tool.name}
                                                className="flex items-center gap-3 rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] p-3"
                                            >
                                                <div className="min-w-0 flex-1">
                                                    <div className="flex flex-wrap items-center gap-1.5">
                                                        <span className="truncate font-mono text-[12px] font-medium text-[var(--fg)]">
                                                            {tool.name}
                                                        </span>
                                                        {tool.defaultRequiresConfirmation && (
                                                            <span className="rounded-[4px] border border-[var(--border)] px-1.5 py-0.5 text-[10px] leading-none text-[var(--fg-muted)]">
                                                                默认确认
                                                            </span>
                                                        )}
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
                                                        aria-checked={tool.requiresConfirmation}
                                                        aria-label={`${tool.name} 调用前确认`}
                                                        disabled={savingTools}
                                                        onClick={() => void toggleTool(tool)}
                                                        className={`relative h-6 w-11 shrink-0 rounded-full border transition-colors duration-150 disabled:opacity-50 ${
                                                            tool.requiresConfirmation
                                                                ? "border-transparent bg-[var(--contrast-bg)]"
                                                                : "border-[var(--border)] bg-[var(--fill)]"
                                                        }`}
                                                    >
                                                        <span className={`absolute left-1 top-1 h-4 w-4 rounded-full bg-[var(--bg-surface)] shadow-sm transition-transform duration-150 ${
                                                            tool.requiresConfirmation
                                                                ? "translate-x-5"
                                                                : "translate-x-0"
                                                        }`}/>
                                                    </button>
                                                    <span className="text-[10px] text-[var(--fg-muted)]">
                                                        {tool.requiresConfirmation ? "调用前确认" : "自动同意"}
                                                    </span>
                                                </div>
                                            </div>
                                        ))}
                                    </div>
                                )}
                            </div>
                        )}
                    </div>
                </div>
            </div>
            <ConfirmDialog
                open={deleteTarget !== null}
                title={deleteTarget?.type === "agents" ? "删除 Agent" : "删除模型"}
                description={deleteTarget
                    ? `确定要删除“${deleteTarget.name}”吗？`
                    : ""}
                confirmLabel="删除"
                tone="danger"
                icon={<TrashIcon className="h-4 w-4"/>}
                onConfirm={() => void confirmDelete()}
                onCancel={() => setDeleteTarget(null)}
            />
        </>,
        document.body,
    );
}

function TabButton({active, onClick, children}: {
    active: boolean;
    onClick: () => void;
    children: ReactNode;
}) {
    return (
        <button
            type="button"
            onClick={onClick}
            className={`inline-flex h-10 items-center justify-center rounded-[8px] px-3.5 text-[12px] font-medium transition-colors sm:h-8 ${
                active
                    ? "bg-[var(--contrast-bg)] text-[var(--contrast-fg)]"
                    : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
            }`}
        >
            {children}
        </button>
    );
}

function SectionHeader({title, actionLabel, onAction}: {
    title: string;
    actionLabel: string;
    onAction: () => void;
}) {
    return (
        <div className="flex items-center justify-between gap-2">
            <h3 className="text-[12px] font-medium text-[var(--fg)]">{title}</h3>
            <button type="button" className={SECONDARY_BUTTON} onClick={onAction}>
                <PlusIcon className="mr-1 h-3.5 w-3.5"/>
                {actionLabel}
            </button>
        </div>
    );
}

function EmptyHint({text}: {text: string}) {
    return (
        <div className="rounded-[10px] border border-dashed border-[var(--border)] px-3 py-8 text-center text-[12px] text-[var(--fg-muted)]">
            {text}
        </div>
    );
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
