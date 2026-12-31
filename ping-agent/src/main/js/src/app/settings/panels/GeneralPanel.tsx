import { useEffect, useMemo, useState } from "react";
import { useTheme } from "next-themes";
import type {
    AgentConfigView,
    ModelConfigView,
    SettingDefinitionView,
    SettingsApi,
} from "../../../sdk";
import { MoonIcon, MonitorIcon, SunIcon } from "../../icons";
import { Button, Switch } from "../../ui";
import { useOptionalPalette } from "../../theme/ThemeProvider";
import { PALETTES } from "../../theme/palettes";
import {
    GLOBAL_SCOPE,
    SETTING_KEYS,
    hasOwnSetting,
    parseDefaultModelRef,
    parseReasoningEffort,
} from "../settingsModel";
import {
    SETTINGS_INPUT_CLASS,
    SETTINGS_LABEL_CLASS,
    SettingsCard,
    SettingsError,
    SettingsGroup,
    SettingsHeader,
    SettingsNotice,
    SettingsRow,
    SettingsSaveBar,
    SettingsTag,
} from "../SettingsShell";

type Props = {
    settingsApi: SettingsApi;
    agents: AgentConfigView[];
    models: ModelConfigView[];
};

const MODES = [
    {value: "light", label: "浅色", icon: <SunIcon className="h-3.5 w-3.5"/>},
    {value: "dark", label: "深色", icon: <MoonIcon className="h-3.5 w-3.5"/>},
    {value: "system", label: "跟随系统", icon: <MonitorIcon className="h-3.5 w-3.5"/>},
] as const;

const SPECIALIZED_KEYS = new Set<string>([
    SETTING_KEYS.toolConfirmations,
    SETTING_KEYS.permissionRules,
    SETTING_KEYS.sshProxies,
    SETTING_KEYS.sshConfigs,
    SETTING_KEYS.workspaceItems,
    SETTING_KEYS.workspaceDefaultId,
    SETTING_KEYS.sessionWorkspaceId,
]);

const KEY_LABELS: Record<string, string> = {
    [SETTING_KEYS.agentDefaultId]: "默认 Agent",
    [SETTING_KEYS.modelDefaultRef]: "全局默认模型",
    [SETTING_KEYS.reasoningEffort]: "默认思考等级",
};

const KEY_HINTS: Record<string, string> = {
    [SETTING_KEYS.agentDefaultId]: "新会话默认使用的 Agent；未设置时使用 ID 最小的 Agent。",
    [SETTING_KEYS.modelDefaultRef]: "覆盖所有 Agent 的全局默认模型；未设置时跟随所选 Agent 的模型。",
    [SETTING_KEYS.reasoningEffort]: "全局默认思考等级；未设置时使用模型默认。",
};

const EFFORT_OPTIONS = [
    "default",
    "none",
    "minimal",
    "low",
    "medium",
    "high",
    "xhigh",
    "max",
];

export default function GeneralPanel({settingsApi, agents, models}: Props) {
    const {theme, setTheme} = useTheme();
    const {palette, setPalette} = useOptionalPalette();
    const [definitions, setDefinitions] = useState<SettingDefinitionView[]>([]);
    const [stored, setStored] = useState<Record<string, unknown>>({});
    const [draft, setDraft] = useState<Record<string, unknown>>({});
    const [clearKeys, setClearKeys] = useState<string[]>([]);
    const [loading, setLoading] = useState(true);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState("");
    const [savedMessage, setSavedMessage] = useState("");

    const load = async () => {
        setLoading(true);
        setError("");
        try {
            const [nextDefinitions, valuesView] = await Promise.all([
                settingsApi.findDefinitions(),
                settingsApi.findValues(GLOBAL_SCOPE),
            ]);
            const values = valuesView.values;
            const nextDraft: Record<string, unknown> = {};
            for (const definition of nextDefinitions) {
                nextDraft[definition.key] = hasOwnSetting(values, definition.key)
                    ? values[definition.key]
                    : definition.defaultValue;
            }
            setDefinitions(nextDefinitions);
            setStored(values);
            setDraft(nextDraft);
            setClearKeys([]);
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setLoading(false);
        }
    };

    useEffect(() => {
        void load();
    }, [settingsApi]);

    const visibleDefinitions = useMemo(
        () => definitions.filter(item => !SPECIALIZED_KEYS.has(item.key)),
        [definitions],
    );

    const changedKeys = useMemo(() => {
        const changed: string[] = [];
        for (const definition of visibleDefinitions) {
            if (clearKeys.includes(definition.key)) {
                if (hasOwnSetting(stored, definition.key)) {
                    changed.push(definition.key);
                }
                continue;
            }
            const baseline = hasOwnSetting(stored, definition.key)
                ? stored[definition.key]
                : definition.defaultValue;
            if (JSON.stringify(draft[definition.key]) !== JSON.stringify(baseline)) {
                changed.push(definition.key);
            }
        }
        return changed;
    }, [clearKeys, draft, stored, visibleDefinitions]);

    const dirty = changedKeys.length > 0;

    const updateDraft = (key: string, value: unknown) => {
        setClearKeys(current => current.filter(item => item !== key));
        setDraft(current => ({...current, [key]: value}));
        setSavedMessage("");
    };

    const resetToDefault = (definition: SettingDefinitionView) => {
        setDraft(current => ({...current, [definition.key]: definition.defaultValue}));
        setClearKeys(current => {
            if (!hasOwnSetting(stored, definition.key)) {
                return current.filter(item => item !== definition.key);
            }
            return current.includes(definition.key)
                ? current
                : [...current, definition.key];
        });
        setSavedMessage("");
    };

    const resetDraft = () => {
        const nextDraft: Record<string, unknown> = {};
        for (const definition of visibleDefinitions) {
            nextDraft[definition.key] = hasOwnSetting(stored, definition.key)
                ? stored[definition.key]
                : definition.defaultValue;
        }
        setDraft(nextDraft);
        setClearKeys([]);
        setError("");
    };

    const save = async () => {
        if (saving || !dirty) {
            return;
        }
        setSaving(true);
        setError("");
        setSavedMessage("");
        try {
            const values: Record<string, unknown> = {};
            const clear: string[] = [];
            for (const key of changedKeys) {
                if (clearKeys.includes(key)) {
                    clear.push(key);
                    continue;
                }
                const definition = visibleDefinitions.find(item => item.key === key);
                if (!definition) {
                    continue;
                }
                const encoded = encodeValue(definition, draft[key]);
                if (encoded === null || encoded === undefined) {
                    clear.push(key);
                } else {
                    values[key] = encoded;
                }
            }
            const result = await settingsApi.patchValues(GLOBAL_SCOPE, {values, clear});
            setStored(result.values);
            const nextDraft: Record<string, unknown> = {};
            for (const definition of visibleDefinitions) {
                nextDraft[definition.key] = hasOwnSetting(result.values, definition.key)
                    ? result.values[definition.key]
                    : definition.defaultValue;
            }
            setDraft(nextDraft);
            setClearKeys([]);
            setSavedMessage("全局设置已保存");
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
        }
    };

    const currentMode = theme ?? "system";

    return (
        <div>
            <SettingsHeader
                title="通用"
                description="外观偏好保存在本机；全局默认设置由后端设置服务统一保存。"
            />
            <div className="space-y-5">
                <SettingsError message={error} onDismiss={() => setError("")}/>

                <SettingsGroup title="外观" description="明暗模式与配色主题仅影响当前设备展示。">
                    <SettingsCard>
                        <div className="space-y-4 p-3.5">
                            <div>
                                <div className={SETTINGS_LABEL_CLASS}>明暗模式</div>
                                <div className="grid grid-cols-3 gap-1 rounded-[8px] bg-[var(--fill-soft)] p-1 sm:max-w-[320px]">
                                    {MODES.map(item => {
                                        const active = currentMode === item.value;
                                        return (
                                            <button
                                                key={item.value}
                                                type="button"
                                                aria-pressed={active}
                                                onClick={() => setTheme(item.value)}
                                                className={`flex items-center justify-center gap-1.5 rounded-[6px] px-2 py-1.5 text-[11px] transition-colors ${
                                                    active
                                                        ? "bg-[var(--bg-surface)] font-medium text-[var(--fg)] shadow-sm"
                                                        : "text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                                }`}
                                            >
                                                {item.icon}
                                                <span>{item.label}</span>
                                            </button>
                                        );
                                    })}
                                </div>
                            </div>

                            <div>
                                <div className={SETTINGS_LABEL_CLASS}>配色主题</div>
                                <div className="grid gap-2 sm:grid-cols-2">
                                    {PALETTES.map(item => {
                                        const active = palette === item.id;
                                        return (
                                            <button
                                                key={item.id}
                                                type="button"
                                                role="radio"
                                                aria-checked={active}
                                                disabled={!setPalette}
                                                onClick={() => setPalette?.(item.id)}
                                                className={`flex items-center gap-2.5 rounded-[8px] border px-2.5 py-2 text-left transition-colors ${
                                                    active
                                                        ? "border-[var(--ring)] bg-[var(--fill-soft)]"
                                                        : "border-[var(--border)] bg-[var(--bg-deep)] hover:bg-[var(--fill-soft)]"
                                                }`}
                                            >
                                                <span className="flex items-center -space-x-1">
                                                    {item.swatches.map(color => (
                                                        <span
                                                            key={color}
                                                            className="h-4 w-4 rounded-full border border-[var(--border)]"
                                                            style={{backgroundColor: color}}
                                                        />
                                                    ))}
                                                </span>
                                                <span className="min-w-0 flex-1 truncate text-[12px] font-medium text-[var(--fg)]">
                                                    {item.label}
                                                </span>
                                                {active && <SettingsTag tone="accent">当前</SettingsTag>}
                                            </button>
                                        );
                                    })}
                                </div>
                            </div>
                        </div>
                    </SettingsCard>
                </SettingsGroup>

                <SettingsGroup
                    title="全局默认"
                    description="由设置定义 schema 驱动渲染，作用域为全局；会话未覆盖时继承这里的值。"
                >
                    {loading ? (
                        <div className="rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] px-4 py-8 text-center text-[12px] text-[var(--fg-muted)]">
                            正在加载设置定义...
                        </div>
                    ) : visibleDefinitions.length === 0 ? (
                        <SettingsNotice message="当前没有可编辑的通用设置定义。"/>
                    ) : (
                        <SettingsCard>
                            <div className="divide-y divide-[var(--border)]">
                                {visibleDefinitions.map(definition => (
                                    <SchemaField
                                        key={definition.key}
                                        definition={definition}
                                        value={draft[definition.key]}
                                        overridden={hasOwnSetting(stored, definition.key)}
                                        cleared={clearKeys.includes(definition.key)}
                                        agents={agents}
                                        models={models}
                                        onChange={value => updateDraft(definition.key, value)}
                                        onReset={() => resetToDefault(definition)}
                                    />
                                ))}
                            </div>
                        </SettingsCard>
                    )}
                </SettingsGroup>

                {savedMessage && <SettingsNotice tone="success" message={savedMessage}/>}

                <SettingsSaveBar
                    dirty={dirty}
                    saving={saving}
                    onSave={() => void save()}
                    onReset={resetDraft}
                    saveLabel="保存全局设置"
                />
            </div>
        </div>
    );
}

function SchemaField({definition, value, overridden, cleared, agents, models, onChange, onReset}: {
    definition: SettingDefinitionView;
    value: unknown;
    overridden: boolean;
    cleared: boolean;
    agents: AgentConfigView[];
    models: ModelConfigView[];
    onChange: (value: unknown) => void;
    onReset: () => void;
}) {
    const label = KEY_LABELS[definition.key] ?? definition.description ?? definition.key;
    const hint = KEY_LABELS[definition.key]
        ? KEY_HINTS[definition.key] ?? definition.description
        : definition.key;
    const showReset = overridden && !cleared;

    return (
        <SettingsRow
            title={(
                <>
                    <span>{label}</span>
                    {overridden && !cleared && <SettingsTag tone="accent">已覆盖</SettingsTag>}
                </>
            )}
            description={hint}
            className="flex-col gap-2 sm:flex-row sm:items-center"
        >
            <div className="flex w-full min-w-0 items-center gap-2">
                <div className="min-w-0 flex-1 sm:flex-none">
                    {renderControl(definition, value, agents, models, onChange)}
                </div>
                {showReset && (
                    <Button variant="ghost" size="sm" className="shrink-0" onClick={onReset}>
                        恢复默认
                    </Button>
                )}
            </div>
        </SettingsRow>
    );
}

function renderControl(
    definition: SettingDefinitionView,
    value: unknown,
    agents: AgentConfigView[],
    models: ModelConfigView[],
    onChange: (value: unknown) => void,
) {
    if (definition.key === SETTING_KEYS.agentDefaultId) {
        const selected = value === null || value === undefined ? "" : String(value);
        return (
            <select
                aria-label="默认 Agent"
                className={`${SETTINGS_INPUT_CLASS} sm:w-[220px]`}
                value={selected}
                onChange={event => onChange(event.target.value === "" ? null : Number(event.target.value))}
            >
                <option value="">未设置（跟随 Agent 默认）</option>
                {agents.map(agent => (
                    <option key={agent.id} value={agent.id}>{agent.name}</option>
                ))}
            </select>
        );
    }
    if (definition.key === SETTING_KEYS.modelDefaultRef) {
        const ref = parseDefaultModelRef(value);
        const selected = ref.configId === null ? "" : String(ref.configId);
        return (
            <select
                aria-label="全局默认模型"
                className={`${SETTINGS_INPUT_CLASS} sm:w-[240px]`}
                value={selected}
                onChange={event => {
                    if (event.target.value === "") {
                        onChange(null);
                        return;
                    }
                    const model = models.find(item => item.id === Number(event.target.value));
                    onChange(model ? {config_id: model.id, model_name: model.model} : null);
                }}
            >
                <option value="">未设置（跟随 Agent 默认）</option>
                {models.map(model => (
                    <option key={model.id} value={model.id}>
                        {model.name} · {model.model}
                    </option>
                ))}
            </select>
        );
    }
    if (definition.key === SETTING_KEYS.reasoningEffort) {
        return (
            <select
                aria-label="默认思考等级"
                className={`${SETTINGS_INPUT_CLASS} sm:w-[200px]`}
                value={parseReasoningEffort(value)}
                onChange={event => onChange(event.target.value)}
            >
                {EFFORT_OPTIONS.map(level => (
                    <option key={level} value={level}>
                        {level === "default" ? "默认" : level}
                    </option>
                ))}
            </select>
        );
    }
    switch (definition.valueType.toUpperCase()) {
        case "BOOLEAN":
            return (
                <Switch
                    checked={value === true}
                    onChange={() => onChange(!(value === true))}
                    ariaLabel={definition.key}
                />
            );
        case "INTEGER":
        case "LONG":
        case "DECIMAL":
            return (
                <input
                    aria-label={definition.key}
                    className={`${SETTINGS_INPUT_CLASS} sm:w-[180px]`}
                    type="number"
                    step={definition.valueType.toUpperCase() === "DECIMAL" ? "0.1" : "1"}
                    value={value === null || value === undefined ? "" : String(value)}
                    onChange={event => onChange(event.target.value === "" ? null : Number(event.target.value))}
                />
            );
        case "JSON":
            return (
                <textarea
                    aria-label={definition.key}
                    className={`${SETTINGS_INPUT_CLASS} h-auto min-h-[34px] py-1.5 sm:w-[260px]`}
                    value={typeof value === "string" ? value : JSON.stringify(value ?? null)}
                    onChange={event => onChange(event.target.value)}
                />
            );
        default:
            return (
                <input
                    aria-label={definition.key}
                    className={`${SETTINGS_INPUT_CLASS} sm:w-[240px]`}
                    value={value === null || value === undefined ? "" : String(value)}
                    onChange={event => onChange(event.target.value)}
                />
            );
    }
}

function encodeValue(definition: SettingDefinitionView, value: unknown): unknown {
    if (definition.valueType.toUpperCase() === "JSON" && typeof value === "string") {
        try {
            return JSON.parse(value);
        } catch {
            throw new Error(`设置项 ${definition.key} 需要合法的 JSON`);
        }
    }
    if (definition.valueType.toUpperCase() === "BOOLEAN") {
        return value === true;
    }
    if (["INTEGER", "LONG", "DECIMAL"].includes(definition.valueType.toUpperCase())) {
        if (value === "" || value === null || value === undefined) {
            return null;
        }
        const number = Number(value);
        if (!Number.isFinite(number)) {
            throw new Error(`设置项 ${definition.key} 需要数字`);
        }
        return number;
    }
    return value;
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
