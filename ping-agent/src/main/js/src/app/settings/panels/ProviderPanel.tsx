import { useRef, useState } from "react";
import type { FormEvent } from "react";
import type {
    ConfigApi,
    ModelConfigInput,
    ModelConfigView,
    ProviderModelView,
} from "../../../sdk";
import ConfirmDialog from "../../ConfirmDialog";
import { ChevronLeftIcon, PlusIcon, TrashIcon } from "../../icons";
import SearchableModelSelect from "../../SearchableModelSelect";
import { Button, EmptyHint, IconButton } from "../../ui";
import { SettingsError, SettingsField, SettingsHeader, SettingsTag } from "../SettingsShell";

type Props = {
    api: ConfigApi;
    models: ModelConfigView[];
    onModelsChanged: () => Promise<void>;
};

type Selection = number | "new" | null;

type ModelDraft = {
    name: string;
    baseUrl: string;
    model: string;
    temperature: string;
    apiKey: string;
};

const EMPTY_MODEL: ModelDraft = {
    name: "",
    baseUrl: "",
    model: "",
    temperature: "",
    apiKey: "",
};

export default function ProviderPanel({api, models, onModelsChanged}: Props) {
    const [selected, setSelected] = useState<Selection>(null);
    const [draft, setDraft] = useState<ModelDraft>(EMPTY_MODEL);
    const [initial, setInitial] = useState<ModelDraft>(EMPTY_MODEL);
    const [providerModels, setProviderModels] = useState<ProviderModelView[]>([]);
    const [loadingModels, setLoadingModels] = useState(false);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState("");
    const [deleteTarget, setDeleteTarget] = useState<ModelConfigView | null>(null);
    const seqRef = useRef(0);

    const openCreate = () => {
        setSelected("new");
        setDraft(EMPTY_MODEL);
        setInitial(EMPTY_MODEL);
        setProviderModels([]);
        setError("");
    };

    const loadProviderModels = async (
        baseUrl: string,
        apiKey: string,
        configId: number | null,
        silent = false,
    ) => {
        const seq = ++seqRef.current;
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
            if (seq !== seqRef.current) {
                return;
            }
            setProviderModels(list);
            if (!silent) {
                setDraft(current => {
                    if (current.model && list.some(item => item.id === current.model)) {
                        return current;
                    }
                    return list.length > 0 ? {...current, model: list[0].id} : current;
                });
            }
        } catch (cause) {
            if (seq !== seqRef.current) {
                return;
            }
            setProviderModels([]);
            if (!silent) {
                setError(messageOf(cause));
            }
        } finally {
            if (seq === seqRef.current) {
                setLoadingModels(false);
            }
        }
    };

    const openEdit = (model: ModelConfigView) => {
        const next: ModelDraft = {
            name: model.name,
            baseUrl: model.baseUrl,
            model: model.model,
            temperature: model.temperature === null ? "" : String(model.temperature),
            apiKey: "",
        };
        setSelected(model.id);
        setDraft(next);
        setInitial(next);
        setProviderModels([]);
        setError("");
        void loadProviderModels(model.baseUrl, "", model.id, true);
    };

    const closeDetail = () => {
        setSelected(null);
        setError("");
    };

    const dirty = selected === "new"
        ? draft.name.trim() !== "" || draft.baseUrl.trim() !== ""
        : selected !== null && JSON.stringify(draft) !== JSON.stringify(initial);

    const submit = async (event?: FormEvent) => {
        event?.preventDefault();
        if (saving || selected === null) {
            return;
        }
        if (!draft.name.trim()) {
            setError("供应商名称不能为空");
            return;
        }
        if (!draft.baseUrl.trim()) {
            setError("接口地址不能为空");
            return;
        }
        if (!draft.model.trim()) {
            setError("请选择供应商模型");
            return;
        }
        setSaving(true);
        setError("");
        try {
            const temperatureText = draft.temperature.trim();
            const input: ModelConfigInput = {
                name: draft.name.trim(),
                baseUrl: draft.baseUrl.trim(),
                model: draft.model.trim(),
                apiKey: draft.apiKey,
                temperature: temperatureText === "" ? null : Number(temperatureText),
            };
            if (selected === "new") {
                const created = await api.createModel(input);
                await onModelsChanged();
                const next: ModelDraft = {
                    name: created.name,
                    baseUrl: created.baseUrl,
                    model: created.model,
                    temperature: created.temperature === null ? "" : String(created.temperature),
                    apiKey: "",
                };
                setSelected(created.id);
                setDraft(next);
                setInitial(next);
            } else {
                const updated = await api.updateModel(selected, input);
                await onModelsChanged();
                const next: ModelDraft = {
                    name: updated.name,
                    baseUrl: updated.baseUrl,
                    model: updated.model,
                    temperature: updated.temperature === null ? "" : String(updated.temperature),
                    apiKey: "",
                };
                setDraft(next);
                setInitial(next);
            }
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
            await api.deleteModel(target.id);
            if (selected === target.id) {
                setSelected(null);
            }
            await onModelsChanged();
        } catch (cause) {
            setError(messageOf(cause));
        }
    };

    const currentModel = typeof selected === "number"
        ? models.find(item => item.id === selected)
        : undefined;

    return (
        <div>
            <SettingsHeader
                title="模型供应商"
                description="维护提供商接口地址、密钥与模型列表；列表选择后在右侧编辑详情。"
                actions={selected === null ? (
                    <Button variant="primary" size="sm" onClick={openCreate}>
                        <PlusIcon className="h-3.5 w-3.5"/>
                        新建供应商
                    </Button>
                ) : undefined}
            />
            <SettingsError message={error} onDismiss={() => setError("")}/>

            <div className="mt-3 grid gap-4 md:grid-cols-[230px_minmax(0,1fr)]">
                <div className={selected !== null ? "hidden md:block" : "block"}>
                    {models.length === 0 ? (
                        <EmptyHint
                            text="还没有模型供应商配置"
                            action={(
                                <Button variant="primary" size="sm" onClick={openCreate}>
                                    新建供应商
                                </Button>
                            )}
                        />
                    ) : (
                        <div className="space-y-1.5">
                            {models.map(model => {
                                const active = selected === model.id;
                                return (
                                    <button
                                        key={model.id}
                                        type="button"
                                        onClick={() => openEdit(model)}
                                        className={`flex w-full items-center gap-2.5 rounded-[8px] border px-2.5 py-2 text-left transition-colors ${
                                            active
                                                ? "border-[var(--ring)] bg-[var(--fill-soft)]"
                                                : "border-[var(--border)] bg-[var(--bg-deep)] hover:bg-[var(--fill-soft)]"
                                        }`}
                                    >
                                        <span className="min-w-0 flex-1">
                                            <span className="flex items-center gap-1.5">
                                                <span className="truncate text-[12px] font-medium text-[var(--fg)]">
                                                    {model.name}
                                                </span>
                                                {model.hasApiKey && <SettingsTag>Key</SettingsTag>}
                                            </span>
                                            <span className="mt-0.5 block truncate text-[10px] leading-4 text-[var(--fg-muted)]">
                                                {model.model}
                                            </span>
                                            <span className="mt-0.5 block truncate text-[10px] leading-4 text-[var(--fg-faint)]">
                                                {model.baseUrl}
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
                        <EmptyHint text="从左侧选择一个供应商查看详情，或新建供应商。"/>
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
                                        aria-label="返回供应商列表"
                                        onClick={closeDetail}
                                    >
                                        <ChevronLeftIcon className="h-4 w-4"/>
                                    </IconButton>
                                    <h4 className="truncate text-[13px] font-medium text-[var(--fg)] sm:text-[12px]">
                                        {selected === "new" ? "新建供应商" : "编辑供应商"}
                                    </h4>
                                </div>
                                {typeof selected === "number" && (
                                    <IconButton
                                        size="md"
                                        tone="danger"
                                        aria-label="删除模型"
                                        title="删除供应商"
                                        onClick={() => {
                                            const target = models.find(item => item.id === selected);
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
                                <SettingsField label="供应商名称">
                                    <input
                                        aria-label="供应商名称"
                                        className="h-9 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)]"
                                        value={draft.name}
                                        onChange={event => setDraft({...draft, name: event.target.value})}
                                        placeholder="例如：Magpie"
                                        required
                                    />
                                </SettingsField>
                                <SettingsField label="API Key">
                                    <input
                                        aria-label="API Key"
                                        className="h-9 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)]"
                                        type="password"
                                        value={draft.apiKey}
                                        onChange={event => setDraft({...draft, apiKey: event.target.value})}
                                        placeholder={currentModel?.hasApiKey
                                            ? `已配置 ${currentModel.apiKeyMasked}，留空保持不变`
                                            : "可选"}
                                    />
                                </SettingsField>
                                <div className="sm:col-span-2">
                                    <SettingsField label="接口地址">
                                        <div className="flex items-center gap-2">
                                            <input
                                                aria-label="接口地址"
                                                className="h-9 min-w-0 flex-1 rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)]"
                                                value={draft.baseUrl}
                                                onChange={event => {
                                                    setDraft({...draft, baseUrl: event.target.value});
                                                    setProviderModels([]);
                                                }}
                                                placeholder="https://api.example.com 或 http://127.0.0.1:3425"
                                                required
                                            />
                                            <Button
                                                variant="secondary"
                                                size="sm"
                                                disabled={loadingModels}
                                                onClick={() => void loadProviderModels(
                                                    draft.baseUrl,
                                                    draft.apiKey,
                                                    typeof selected === "number" ? selected : null,
                                                )}
                                            >
                                                {loadingModels ? "拉取中..." : "拉取模型"}
                                            </Button>
                                        </div>
                                    </SettingsField>
                                    {providerModels.length > 0 && (
                                        <div className="mt-1.5 text-[10px] leading-4 text-[var(--fg-muted)]">
                                            已拉取 {providerModels.length} 个模型
                                        </div>
                                    )}
                                </div>
                                <div className="sm:col-span-2">
                                    <SettingsField
                                        label="供应商模型"
                                        hint="该供应商配置默认选中的模型；聊天中可随时切换模型与思考等级。"
                                    >
                                        <SearchableModelSelect
                                            models={providerModels}
                                            value={draft.model}
                                            onChange={id => setDraft({...draft, model: id})}
                                        />
                                    </SettingsField>
                                </div>
                                <SettingsField label="温度（0-2，可选）">
                                    <input
                                        aria-label="温度"
                                        className="h-9 w-full rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)]"
                                        type="number"
                                        min="0"
                                        max="2"
                                        step="0.1"
                                        value={draft.temperature}
                                        onChange={event => setDraft({...draft, temperature: event.target.value})}
                                        placeholder="默认"
                                    />
                                </SettingsField>
                            </div>

                            <div className="mt-4 flex items-center justify-end gap-2">
                                <Button variant="secondary" size="sm" onClick={closeDetail} disabled={saving}>
                                    取消
                                </Button>
                                <Button
                                    type="submit"
                                    variant="primary"
                                    size="sm"
                                    disabled={saving || !dirty || !draft.model.trim()}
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
                title="删除供应商"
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
