import { useEffect, useState } from "react";
import type { FormEvent } from "react";
import type {
    AgentConfigInput,
    AgentConfigView,
    ConfigApi,
    FileApi,
    ModelConfigView,
    SettingsApi,
} from "../../../sdk";
import AgentAvatar from "../../AgentAvatar";
import AvatarPicker from "../../AvatarPicker";
import ConfirmDialog from "../../ConfirmDialog";
import { ChevronLeftIcon, PlusIcon, TrashIcon } from "../../icons";
import { Button, EmptyHint, IconButton } from "../../ui";
import { SettingsError, SettingsField, SettingsHeader, SettingsTag } from "../SettingsShell";
import { GLOBAL_SCOPE, SETTING_KEYS, parseAgentId } from "../settingsModel";

type Props = {
    api: ConfigApi;
    settingsApi: SettingsApi;
    fileApi: FileApi;
    agents: AgentConfigView[];
    models: ModelConfigView[];
    onAgentsChanged: () => Promise<void>;
};

type Selection = number | "new" | null;

type AgentDraft = {
    name: string;
    avatar: string;
    systemPrompt: string;
    modelId: string;
    defaultAgent: boolean;
};

const EMPTY_AGENT: AgentDraft = {
    name: "",
    avatar: "",
    systemPrompt: "",
    modelId: "",
    defaultAgent: false,
};

export default function AgentPanel({api, settingsApi, fileApi, agents, models, onAgentsChanged}: Props) {
    const [selected, setSelected] = useState<Selection>(null);
    const [defaultAgentId, setDefaultAgentId] = useState<number | null>(null);
    const [draft, setDraft] = useState<AgentDraft>(EMPTY_AGENT);
    const [initial, setInitial] = useState<AgentDraft>(EMPTY_AGENT);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState("");
    const [deleteTarget, setDeleteTarget] = useState<AgentConfigView | null>(null);

    useEffect(() => {
        let cancelled = false;
        void settingsApi.resolve([GLOBAL_SCOPE]).then(resolved => {
            if (!cancelled) {
                setDefaultAgentId(parseAgentId(resolved.values[SETTING_KEYS.agentDefaultId]));
            }
        }).catch(() => undefined);
        return () => {
            cancelled = true;
        };
    }, [settingsApi]);

    const openCreate = () => {
        const next = {...EMPTY_AGENT, defaultAgent: defaultAgentId === null && agents.length === 0};
        setSelected("new");
        setDraft(next);
        setInitial(next);
        setError("");
    };

    const openEdit = (agent: AgentConfigView) => {
        const next: AgentDraft = {
            name: agent.name,
            avatar: agent.avatar,
            systemPrompt: agent.systemPrompt,
            modelId: agent.modelId === null ? "" : String(agent.modelId),
            defaultAgent: agent.id === defaultAgentId,
        };
        setSelected(agent.id);
        setDraft(next);
        setInitial(next);
        setError("");
    };

    const closeDetail = () => {
        setSelected(null);
        setError("");
    };

    const dirty = selected === "new"
        ? draft.name.trim() !== ""
        : selected !== null && JSON.stringify(draft) !== JSON.stringify(initial);

    const resetDraft = () => {
        setDraft(initial);
        setError("");
    };

    const submit = async (event?: FormEvent) => {
        event?.preventDefault();
        if (saving || selected === null) {
            return;
        }
        if (!draft.name.trim()) {
            setError("名称不能为空");
            return;
        }
        setSaving(true);
        setError("");
        try {
            const input: AgentConfigInput = {
                name: draft.name.trim(),
                avatar: draft.avatar.trim(),
                systemPrompt: draft.systemPrompt,
                modelId: draft.modelId === "" ? null : Number(draft.modelId),
            };
            const saved = selected === "new"
                ? await api.createAgent(input)
                : await api.updateAgent(selected, input);
            if (draft.defaultAgent) {
                await settingsApi.putValue(GLOBAL_SCOPE, SETTING_KEYS.agentDefaultId, saved.id);
                setDefaultAgentId(saved.id);
            } else if (defaultAgentId === saved.id) {
                await settingsApi.deleteValue(GLOBAL_SCOPE, SETTING_KEYS.agentDefaultId);
                setDefaultAgentId(null);
            }
            await onAgentsChanged();
            const next: AgentDraft = {
                name: saved.name,
                avatar: saved.avatar,
                systemPrompt: saved.systemPrompt,
                modelId: saved.modelId === null ? "" : String(saved.modelId),
                defaultAgent: draft.defaultAgent,
            };
            setSelected(saved.id);
            setDraft(next);
            setInitial(next);
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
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
            await api.deleteAgent(target.id);
            if (selected === target.id) {
                setSelected(null);
            }
            await onAgentsChanged();
        } catch (cause) {
            setError(messageOf(cause));
        }
    };

    const modelName = (modelId: number | null) => modelId === null
        ? "未指定模型"
        : models.find(item => item.id === modelId)?.name ?? "未指定模型";

    return (
        <div>
            <SettingsHeader
                title="Agent"
                description="管理 Agent 的角色设定、模型与头像；列表选择后再编辑详情。"
                actions={selected === null ? (
                    <Button variant="primary" size="sm" onClick={openCreate}>
                        <PlusIcon className="h-3.5 w-3.5"/>
                        新建 Agent
                    </Button>
                ) : undefined}
            />
            <SettingsError message={error} onDismiss={() => setError("")}/>

            <div className="mt-3 grid gap-4 md:grid-cols-[230px_minmax(0,1fr)]">
                <div className={selected !== null ? "hidden md:block" : "block"}>
                    {agents.length === 0 ? (
                        <EmptyHint
                            text="还没有 Agent"
                            action={(
                                <Button variant="primary" size="sm" onClick={openCreate}>
                                    新建 Agent
                                </Button>
                            )}
                        />
                    ) : (
                        <div className="space-y-1.5">
                            {agents.map(agent => {
                                const active = selected === agent.id;
                                return (
                                    <button
                                        key={agent.id}
                                        type="button"
                                        onClick={() => openEdit(agent)}
                                        className={`flex w-full items-center gap-2.5 rounded-[8px] border px-2.5 py-2 text-left transition-colors ${
                                            active
                                                ? "border-[var(--ring)] bg-[var(--fill-soft)]"
                                                : "border-[var(--border)] bg-[var(--bg-deep)] hover:bg-[var(--fill-soft)]"
                                        }`}
                                    >
                                        <span className="flex h-8 w-8 shrink-0 items-center justify-center overflow-hidden rounded-[7px] border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg-muted)]">
                                            <AgentAvatar agent={agent} iconClassName="h-4 w-4"/>
                                        </span>
                                        <span className="min-w-0 flex-1">
                                            <span className="flex items-center gap-1.5">
                                                <span className="truncate text-[12px] font-medium text-[var(--fg)]">
                                                    {agent.name}
                                                </span>
                                                {defaultAgentId === agent.id && <SettingsTag tone="accent">默认</SettingsTag>}
                                            </span>
                                            <span className="mt-0.5 block truncate text-[10px] leading-4 text-[var(--fg-muted)]">
                                                {modelName(agent.modelId)}
                                            </span>
                                        </span>
                                    </button>
                                );
                            })}
                        </div>
                    )}
                </div>

                <div className={selected === null ? "hidden md:block" : "block"}>
                    {selected === null ? (
                        <EmptyHint text="从左侧选择一个 Agent 查看详情，或新建 Agent。"/>
                    ) : (
                        <form
                            onSubmit={event => void submit(event)}
                            className="rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] p-3.5"
                        >
                            <div className="mb-4 flex items-center justify-between gap-2">
                                <div className="flex min-w-0 items-center gap-2">
                                    <IconButton
                                        size="md"
                                        className="md:hidden"
                                        aria-label="返回 Agent 列表"
                                        onClick={closeDetail}
                                    >
                                        <ChevronLeftIcon className="h-4 w-4"/>
                                    </IconButton>
                                    <h4 className="truncate text-[13px] font-medium text-[var(--fg)] sm:text-[12px]">
                                        {selected === "new" ? "新建 Agent" : "编辑 Agent"}
                                    </h4>
                                </div>
                                {selected !== "new" && typeof selected === "number" && (
                                    <IconButton
                                        size="md"
                                        tone="danger"
                                        aria-label="删除 Agent"
                                        title="删除 Agent"
                                        onClick={() => {
                                            const target = agents.find(item => item.id === selected);
                                            if (target) {
                                                setDeleteTarget(target);
                                            }
                                        }}
                                    >
                                        <TrashIcon className="h-3.5 w-3.5"/>
                                    </IconButton>
                                )}
                            </div>

                            <div className="grid gap-3 sm:grid-cols-2">
                                <SettingsField label="名称">
                                    <input
                                        className="h-9 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)]"
                                        value={draft.name}
                                        onChange={event => setDraft({...draft, name: event.target.value})}
                                        placeholder="例如：代码助手"
                                        required
                                    />
                                </SettingsField>
                                <SettingsField label="模型">
                                    <select
                                        className="h-9 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)]"
                                        value={draft.modelId}
                                        onChange={event => setDraft({...draft, modelId: event.target.value})}
                                    >
                                        <option value="">未指定（跟随全局默认模型）</option>
                                        {models.map(model => (
                                            <option key={model.id} value={model.id}>
                                                {model.name} · {model.model}
                                            </option>
                                        ))}
                                    </select>
                                </SettingsField>
                                <div className="sm:col-span-2">
                                    <SettingsField label="头像">
                                        <AvatarPicker
                                            name={draft.name}
                                            avatar={draft.avatar}
                                            fileApi={fileApi}
                                            onChange={next => setDraft({...draft, avatar: next})}
                                        />
                                    </SettingsField>
                                </div>
                                <SettingsField label="系统提示词" className="sm:col-span-2">
                                    <textarea
                                        className="min-h-[130px] w-full resize-y rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 py-2 text-[12px] leading-5 text-[var(--fg)] outline-none focus:border-[var(--ring)]"
                                        value={draft.systemPrompt}
                                        onChange={event => setDraft({...draft, systemPrompt: event.target.value})}
                                        placeholder="描述 Agent 的角色、语气和边界"
                                    />
                                </SettingsField>
                            </div>

                            <label className="mt-3 flex items-center gap-2 text-[12px] text-[var(--fg)]">
                                <input
                                    type="checkbox"
                                    checked={draft.defaultAgent}
                                    onChange={event => setDraft({...draft, defaultAgent: event.target.checked})}
                                    className="h-4 w-4 accent-[var(--contrast-bg)]"
                                />
                                设为默认 Agent
                            </label>

                            <div className="mt-4 flex items-center justify-end gap-2">
                                <Button variant="secondary" size="sm" onClick={closeDetail} disabled={saving}>
                                    取消
                                </Button>
                                <Button
                                    type="submit"
                                    variant="primary"
                                    size="sm"
                                    disabled={saving || !dirty}
                                >
                                    {saving ? "保存中..." : "保存"}
                                </Button>
                            </div>
                        </form>
                    )}
                </div>
            </div>

            <ConfirmDialog
                open={deleteTarget !== null}
                title="删除 Agent"
                description={deleteTarget ? `确定要删除“${deleteTarget.name}”吗？` : ""}
                confirmLabel="删除"
                tone="danger"
                icon={<TrashIcon className="h-4 w-4"/>}
                onConfirm={() => void confirmDelete()}
                onCancel={() => setDeleteTarget(null)}
            />
        </div>
    );
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
