import { useEffect, useMemo, useState } from "react";
import type {
    AgentConfigView,
    ConfigApi,
    ModelConfigView,
    SessionApi,
    SessionUpdateInput,
    SessionView,
    SettingsApi,
    ToolConfigView,
} from "../sdk";
import type { PermissionRuleInput } from "../sdk";
import { SettingsIcon } from "./icons";
import PermissionRulesEditor from "./settings/PermissionRulesEditor";
import {
    GLOBAL_SCOPE,
    PERMISSION_EFFECT_LABELS,
    REASONING_EFFORT_OPTIONS,
    SETTING_KEYS,
    hasOwnSetting,
    parseAgentId,
    parseBooleanMap,
    parseDefaultModelRef,
    parsePermissionRules,
    parseReasoningEffort,
    samePermissionRules,
    serializePermissionRules,
    type PermissionRuleView,
} from "./settings/settingsModel";
import { SettingsError, SettingsNotice, SettingsTag } from "./settings/SettingsShell";
import { Button, Dialog, EmptyHint, SearchInput, Switch } from "./ui";

type Props = {
    open: boolean;
    session: SessionView | null;
    agents: AgentConfigView[];
    models: ModelConfigView[];
    configApi: ConfigApi;
    sessionApi: SessionApi;
    settingsApi?: SettingsApi;
    initialAgentId: number | null;
    initialModelId?: number | null;
    initialModelName?: string | null;
    initialReasoningEffort?: string;
    initialToolConfirmations: Record<string, boolean> | null;
    initialPermissionRules?: PermissionRuleInput[] | null;
    onClose: () => void;
    onSaveConfig?: (sessionId: string, input: Partial<SessionUpdateInput>) => Promise<SessionView>;
    onSaved: (saved: {
        agentId: number | null;
        toolConfirmations: Record<string, boolean>;
        modelId: number | null;
        modelName: string | null;
        reasoningEffort: string;
        permissionRules?: PermissionRuleView[];
    }) => void;
};

type ModelRef = {modelId: number | null; modelName: string | null};

type InitialState = {
    agentId: number | null;
    agentOverridden: boolean;
    model: ModelRef;
    modelOverridden: boolean;
    reasoningEffort: string;
    reasoningOverridden: boolean;
    toolOverrides: Record<string, boolean>;
    permissionRules: PermissionRuleView[];
};

const EMPTY_INITIAL: InitialState = {
    agentId: null,
    agentOverridden: false,
    model: {modelId: null, modelName: null},
    modelOverridden: false,
    reasoningEffort: "default",
    reasoningOverridden: false,
    toolOverrides: {},
    permissionRules: [],
};

export default function SessionConfigDialog({
    open,
    session,
    agents,
    models,
    configApi,
    sessionApi,
    settingsApi,
    initialAgentId,
    initialModelId = null,
    initialModelName = null,
    initialReasoningEffort = "default",
    initialToolConfirmations,
    initialPermissionRules = null,
    onClose,
    onSaveConfig,
    onSaved,
}: Props) {
    const [loading, setLoading] = useState(false);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState("");
    const [tools, setTools] = useState<ToolConfigView[]>([]);
    const [initial, setInitial] = useState<InitialState>(EMPTY_INITIAL);
    const [agentChoice, setAgentChoice] = useState<string>("inherit");
    const [modelChoice, setModelChoice] = useState<string>("inherit");
    const [effortChoice, setEffortChoice] = useState<string>("inherit");
    const [toolOverrides, setToolOverrides] = useState<Record<string, boolean>>({});
    const [permissionRules, setPermissionRules] = useState<PermissionRuleView[]>([]);
    const [globalPermissionRules, setGlobalPermissionRules] = useState<PermissionRuleView[]>([]);
    const [globalDefaults, setGlobalDefaults] = useState<InitialState>(EMPTY_INITIAL);
    const [toolQuery, setToolQuery] = useState("");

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
        setInitial(EMPTY_INITIAL);
        setGlobalDefaults(EMPTY_INITIAL);
        setToolOverrides({});
        setPermissionRules([]);
        setGlobalPermissionRules([]);
        setToolQuery("");

        const load = async () => {
            const toolList = await configApi.findTools();
            const existing = sessionId !== null;
            const sessionView = existing ? await sessionApi.findSession(sessionId) : null;
            let globalResolved: Record<string, unknown> = {};
            let sessionValues: Record<string, unknown> = {};
            let globalValues: Record<string, unknown> = {};
            if (settingsApi) {
                const [resolved, globalView] = await Promise.all([
                    settingsApi.resolve([GLOBAL_SCOPE]),
                    settingsApi.findValues(GLOBAL_SCOPE),
                ]);
                globalResolved = resolved.values;
                globalValues = globalView.values;
                if (existing) {
                    const valuesView = await settingsApi.findValues({name: "session", id: sessionId});
                    sessionValues = valuesView.values;
                }
            }
            if (cancelled) {
                return;
            }

            const fallbackAgent = agents[0] ?? null;
            const globalAgentId = settingsApi
                ? parseAgentId(globalResolved[SETTING_KEYS.agentDefaultId]) ?? fallbackAgent?.id ?? null
                : fallbackAgent?.id ?? null;
            const globalModelRef = settingsApi
                ? parseDefaultModelRef(globalResolved[SETTING_KEYS.modelDefaultRef])
                : {configId: null, modelName: null};
            const globalEffort = parseReasoningEffort(globalResolved[SETTING_KEYS.reasoningEffort]);
            const globalRules = settingsApi
                ? parsePermissionRules(globalValues[SETTING_KEYS.permissionRules])
                : [];

            let effectiveAgent: number | null;
            let effectiveModel: ModelRef;
            let effectiveEffort: string;
            let agentOverridden = false;
            let modelOverridden = false;
            let reasoningOverridden = false;
            let nextToolOverrides: Record<string, boolean> = {};
            let nextPermissionRules: PermissionRuleView[] = [];

            if (existing && sessionView) {
                effectiveAgent = sessionView.agentId ?? globalAgentId;
                effectiveModel = {
                    modelId: sessionView.modelId ?? null,
                    modelName: sessionView.modelName ?? null,
                };
                effectiveEffort = parseReasoningEffort(sessionView.reasoningEffort);
                if (settingsApi) {
                    agentOverridden = hasOwnSetting(sessionValues, SETTING_KEYS.agentDefaultId);
                    modelOverridden = hasOwnSetting(sessionValues, SETTING_KEYS.modelDefaultRef);
                    reasoningOverridden = hasOwnSetting(sessionValues, SETTING_KEYS.reasoningEffort);
                    nextToolOverrides = parseBooleanMap(sessionValues[SETTING_KEYS.toolConfirmations]);
                    nextPermissionRules = parsePermissionRules(sessionValues[SETTING_KEYS.permissionRules]);
                } else {
                    agentOverridden = Boolean(sessionView.agentId !== null && sessionView.agentId !== fallbackAgent?.id);
                    modelOverridden = sessionView.modelId !== null || sessionView.modelName !== null;
                    reasoningOverridden = Boolean(sessionView.reasoningEffort && sessionView.reasoningEffort !== "default");
                    const effectiveConfirmations = sessionView.toolConfirmations ?? {};
                    for (const tool of toolList) {
                        const effective = effectiveConfirmations[tool.name] ?? tool.requiresConfirmation;
                        if (effective !== tool.requiresConfirmation) {
                            nextToolOverrides[tool.name] = effective;
                        }
                    }
                    for (const [name, value] of Object.entries(effectiveConfirmations)) {
                        const baseline = toolList.find(tool => tool.name === name)?.requiresConfirmation;
                        if (baseline !== undefined && value !== baseline) {
                            nextToolOverrides[name] = value;
                        }
                    }
                }
            } else {
                const draftAgent = initialAgentId;
                const draftModel = {
                    modelId: initialModelId,
                    modelName: initialModelName,
                };
                const draftEffort = parseReasoningEffort(initialReasoningEffort);
                const modelDiffers = draftModel.modelId !== null
                    && (draftModel.modelId !== globalModelRef.configId
                        || (draftModel.modelName ?? null) !== (globalModelRef.modelName ?? null));
                const effortDiffers = draftEffort !== "default" && draftEffort !== globalEffort;
                agentOverridden = draftAgent !== null && draftAgent !== globalAgentId;
                modelOverridden = modelDiffers;
                reasoningOverridden = effortDiffers;
                effectiveAgent = agentOverridden ? draftAgent : globalAgentId;
                effectiveModel = modelOverridden
                    ? draftModel
                    : {modelId: globalModelRef.configId, modelName: globalModelRef.modelName};
                effectiveEffort = reasoningOverridden
                    ? draftEffort
                    : (globalEffort !== "default" ? globalEffort : draftEffort);
                nextToolOverrides = parseBooleanMap(initialToolConfirmations ?? {});
                nextPermissionRules = parsePermissionRules(initialPermissionRules);
            }

            const nextInitial: InitialState = {
                agentId: effectiveAgent,
                agentOverridden,
                model: effectiveModel,
                modelOverridden,
                reasoningEffort: effectiveEffort,
                reasoningOverridden,
                toolOverrides: nextToolOverrides,
                permissionRules: nextPermissionRules,
            };
            setTools(toolList);
            setInitial(nextInitial);
            setGlobalDefaults({
                ...EMPTY_INITIAL,
                agentId: globalAgentId,
                agentOverridden: false,
                model: {modelId: globalModelRef.configId, modelName: globalModelRef.modelName},
                reasoningEffort: globalEffort,
            });
            setGlobalPermissionRules(globalRules);
            setAgentChoice(agentOverridden && effectiveAgent !== null ? String(effectiveAgent) : "inherit");
            setModelChoice(modelOverridden && effectiveModel.modelId !== null ? String(effectiveModel.modelId) : "inherit");
            setEffortChoice(reasoningOverridden ? effectiveEffort : "inherit");
            setToolOverrides(nextToolOverrides);
            setPermissionRules(nextPermissionRules);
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
    }, [open, sessionId, configApi, sessionApi, settingsApi, initialAgentId,
        initialModelId, initialModelName, initialReasoningEffort,
        initialToolConfirmations, agents]);

    const effectiveAgentLabel = useMemo(() => {
        const agentId = globalDefaults.agentId ?? agents[0]?.id ?? null;
        return agents.find(agent => agent.id === agentId)?.name ?? "默认 Agent";
    }, [agents, globalDefaults.agentId]);

    const effectiveModelLabel = useMemo(() => {
        const modelId = globalDefaults.model.modelId;
        if (modelId === null) {
            return "默认模型";
        }
        const model = models.find(item => item.id === modelId);
        if (!model) {
            return "默认模型";
        }
        return `${model.name} · ${globalDefaults.model.modelName ?? model.model}`;
    }, [globalDefaults.model, models]);

    const filteredTools = useMemo(() => {
        const keyword = toolQuery.trim().toLowerCase();
        if (!keyword) {
            return tools;
        }
        return tools.filter(tool =>
            tool.name.toLowerCase().includes(keyword)
            || tool.description.toLowerCase().includes(keyword));
    }, [toolQuery, tools]);

    const todo = useMemo(() => {
        const input: Partial<SessionUpdateInput> = {};
        const currentAgent = agentChoice === "inherit" ? null : Number(agentChoice);
        const initialAgent = initial.agentOverridden ? initial.agentId : null;
        if (currentAgent !== initialAgent) {
            input.agentId = currentAgent;
        }

        const initialModelId = initial.modelOverridden ? initial.model.modelId : null;
        const currentModelId = modelChoice === "inherit" ? null : Number(modelChoice);
        if (currentModelId !== initialModelId) {
            if (currentModelId === null) {
                input.modelId = null;
                input.modelName = null;
            } else {
                const model = models.find(item => item.id === currentModelId);
                input.modelId = currentModelId;
                input.modelName = model?.model ?? initial.model.modelName ?? null;
            }
        }

        const initialEffort = initial.reasoningOverridden ? initial.reasoningEffort : null;
        const currentEffort = effortChoice === "inherit" ? null : effortChoice;
        if (currentEffort !== initialEffort) {
            input.reasoningEffort = currentEffort;
        }

        if (!sameBooleanMap(toolOverrides, initial.toolOverrides)) {
            input.toolConfirmations = {...toolOverrides};
        }

        return {
            input,
            permissionsChanged: (sessionId === null || settingsApi !== undefined)
                && !samePermissionRules(permissionRules, initial.permissionRules),
        };
    }, [agentChoice, effortChoice, initial, modelChoice, models, permissionRules, sessionId, settingsApi, toolOverrides]);

    const dirty = Object.keys(todo.input).length > 0 || todo.permissionsChanged;

    const toggleTool = (name: string) => {
        setToolOverrides(current => {
            const tool = tools.find(item => item.name === name);
            const next = {...current};
            const currentEffective = current[name] ?? tool?.requiresConfirmation ?? false;
            const nextEffective = !currentEffective;
            if (tool && nextEffective === tool.requiresConfirmation) {
                delete next[name];
            } else {
                next[name] = nextEffective;
            }
            return next;
        });
    };

    const resetTool = (name: string) => {
        setToolOverrides(current => {
            const next = {...current};
            delete next[name];
            return next;
        });
    };

    const resetAll = () => {
        setAgentChoice(initial.agentOverridden && initial.agentId !== null ? String(initial.agentId) : "inherit");
        setModelChoice(initial.modelOverridden && initial.model.modelId !== null ? String(initial.model.modelId) : "inherit");
        setEffortChoice(initial.reasoningOverridden ? initial.reasoningEffort : "inherit");
        setToolOverrides({...initial.toolOverrides});
        setPermissionRules(initial.permissionRules);
        setError("");
    };

    const save = async () => {
        if (saving || loading) {
            return;
        }
        setSaving(true);
        setError("");
        try {
            if (todo.permissionsChanged && settingsApi && sessionId) {
                const stored = serializePermissionRules(permissionRules);
                if (stored.length === 0) {
                    await settingsApi.deleteValue({name: "session", id: sessionId}, SETTING_KEYS.permissionRules);
                } else {
                    await settingsApi.putValue(
                        {name: "session", id: sessionId},
                        SETTING_KEYS.permissionRules,
                        stored,
                    );
                }
            }
            if (Object.keys(todo.input).length > 0 || (!sessionId && todo.permissionsChanged)) {
                if (sessionId) {
                    const saved = onSaveConfig
                        ? await onSaveConfig(sessionId, todo.input)
                        : await sessionApi.updateSession(sessionId, todo.input);
                    const latest = await sessionApi.findSession(sessionId).catch(() => saved);
                    onSaved({
                        agentId: latest.agentId ?? null,
                        toolConfirmations: {...toolOverrides},
                        modelId: latest.modelId ?? null,
                        modelName: latest.modelName ?? null,
                        reasoningEffort: latest.reasoningEffort || "default",
                        permissionRules,
                    });
                } else {
                    const agentId = agentChoice === "inherit"
                        ? globalDefaults.agentId
                        : Number(agentChoice);
                    const selectedModel = modelChoice === "inherit"
                        ? globalDefaults.model
                        : {
                            modelId: Number(modelChoice),
                            modelName: models.find(item => item.id === Number(modelChoice))?.model ?? null,
                        };
                    const effort = effortChoice === "inherit" ? "default" : effortChoice;
                    onSaved({
                        agentId,
                        modelId: selectedModel.modelId,
                        modelName: selectedModel.modelName,
                        reasoningEffort: effort,
                        toolConfirmations: {...toolOverrides},
                        permissionRules,
                    });
                }
            } else if (sessionId) {
                const latest = await sessionApi.findSession(sessionId).catch(() => null);
                if (latest) {
                    onSaved({
                        agentId: latest.agentId ?? null,
                        toolConfirmations: {...toolOverrides},
                        modelId: latest.modelId ?? null,
                        modelName: latest.modelName ?? null,
                        reasoningEffort: latest.reasoningEffort || "default",
                        permissionRules,
                    });
                }
            }
            onClose();
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
        }
    };

    const activeAgentValue = agentChoice;
    const initialAgentOverridden = initial.agentOverridden;
    const modelOverridden = modelChoice !== "inherit";
    const effortOverridden = effortChoice !== "inherit";
    const overrideCount = Object.keys(toolOverrides).length;

    return (
        <Dialog
            open={open}
            title={session ? "会话设置" : "新会话设置"}
            subtitle={session
                ? `${session.title || "新会话"} · ${session.id.slice(0, 8)}`
                : "保存后应用到新建会话；未覆盖项继承全局默认"}
            icon={<SettingsIcon className="h-4 w-4"/>}
            ariaLabel={session ? "会话设置" : "新会话设置"}
            maxWidthClass="max-w-[760px]"
            heightClass="h-[90dvh] max-h-[90dvh] sm:h-[82vh] sm:max-h-[82vh]"
            busy={saving}
            footer={(
                <>
                    {dirty && (
                        <span className="mr-auto text-[11px] text-[var(--fg-muted)]">有未保存的更改</span>
                    )}
                    <Button variant="secondary" onClick={onClose} disabled={saving}>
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
                    <SettingsError message={error} onDismiss={() => setError("")}/>

                    <section className="space-y-2">
                        <div className="flex items-center justify-between gap-2">
                            <h3 className="text-[11px] font-medium text-[var(--fg-muted)]">运行配置</h3>
                            {dirty && (
                                <button
                                    type="button"
                                    onClick={resetAll}
                                    className="text-[11px] text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                >
                                    撤销更改
                                </button>
                            )}
                        </div>
                        <div className="divide-y divide-[var(--border)] overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)]">
                            <div className="flex flex-col gap-2 px-3 py-2.5 sm:flex-row sm:items-center">
                                <div className="min-w-0 flex-1">
                                    <div className="flex flex-wrap items-center gap-1.5 text-[12px] font-medium text-[var(--fg)]">
                                        Agent
                                        {agentChoice === "inherit" ? (
                                            <SettingsTag>继承</SettingsTag>
                                        ) : (
                                            <SettingsTag tone="accent">会话覆盖</SettingsTag>
                                        )}
                                    </div>
                                    <div className="mt-0.5 text-[11px] text-[var(--fg-muted)]">
                                        {agentChoice === "inherit"
                                            ? `继承全局默认：${effectiveAgentLabel}`
                                            : "仅当前会话使用所选 Agent"}
                                    </div>
                                </div>
                                <div className="flex items-center gap-1.5">
                                    <select
                                        aria-label="会话 Agent"
                                        className="h-9 min-w-0 flex-1 rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-2.5 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)] sm:w-[190px] sm:flex-none"
                                        value={activeAgentValue}
                                        onChange={event => setAgentChoice(event.target.value)}
                                    >
                                        <option value="inherit">继承全局默认</option>
                                        {agents.map(agent => (
                                            <option key={agent.id} value={agent.id}>{agent.name}</option>
                                        ))}
                                    </select>
                                    {initialAgentOverridden && agentChoice !== "inherit" && (
                                        <Button variant="ghost" size="sm" onClick={() => setAgentChoice("inherit")}>
                                            恢复继承
                                        </Button>
                                    )}
                                </div>
                            </div>

                            <div className="flex flex-col gap-2 px-3 py-2.5 sm:flex-row sm:items-center">
                                <div className="min-w-0 flex-1">
                                    <div className="flex flex-wrap items-center gap-1.5 text-[12px] font-medium text-[var(--fg)]">
                                        模型
                                        {!modelOverridden ? (
                                            <SettingsTag>继承</SettingsTag>
                                        ) : (
                                            <SettingsTag tone="accent">会话覆盖</SettingsTag>
                                        )}
                                    </div>
                                    <div className="mt-0.5 text-[11px] text-[var(--fg-muted)]">
                                        {!modelOverridden
                                            ? `继承全局默认：${effectiveModelLabel}`
                                            : "仅当前会话使用所选模型"}
                                    </div>
                                </div>
                                <div className="flex items-center gap-1.5">
                                    <select
                                        aria-label="会话模型"
                                        className="h-9 min-w-0 flex-1 rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-2.5 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)] sm:w-[190px] sm:flex-none"
                                        value={modelChoice}
                                        onChange={event => setModelChoice(event.target.value)}
                                    >
                                        <option value="inherit">继承全局默认</option>
                                        {models.map(model => (
                                            <option key={model.id} value={model.id}>
                                                {model.name} · {model.model}
                                            </option>
                                        ))}
                                    </select>
                                    {initial.modelOverridden && modelChoice !== "inherit" && (
                                        <Button variant="ghost" size="sm" onClick={() => setModelChoice("inherit")}>
                                            恢复继承
                                        </Button>
                                    )}
                                </div>
                            </div>

                            <div className="flex flex-col gap-2 px-3 py-2.5 sm:flex-row sm:items-center">
                                <div className="min-w-0 flex-1">
                                    <div className="flex flex-wrap items-center gap-1.5 text-[12px] font-medium text-[var(--fg)]">
                                        思考等级
                                        {!effortOverridden ? (
                                            <SettingsTag>继承</SettingsTag>
                                        ) : (
                                            <SettingsTag tone="accent">会话覆盖</SettingsTag>
                                        )}
                                    </div>
                                    <div className="mt-0.5 text-[11px] text-[var(--fg-muted)]">
                                        {!effortOverridden
                                            ? `继承全局默认：${globalDefaults.reasoningEffort === "default" ? "模型默认" : globalDefaults.reasoningEffort}`
                                            : "仅当前会话使用所选思考等级"}
                                    </div>
                                </div>
                                <div className="flex items-center gap-1.5">
                                    <select
                                        aria-label="会话思考等级"
                                        className="h-9 min-w-0 flex-1 rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-2.5 text-[12px] text-[var(--fg)] outline-none focus:border-[var(--ring)] sm:w-[190px] sm:flex-none"
                                        value={effortChoice}
                                        onChange={event => setEffortChoice(event.target.value)}
                                    >
                                        <option value="inherit">继承全局默认</option>
                                        {REASONING_EFFORT_OPTIONS.filter(item => item.value !== "default").map(option => (
                                            <option key={option.value} value={option.value}>{option.label}</option>
                                        ))}
                                    </select>
                                    {initial.reasoningOverridden && effortChoice !== "inherit" && (
                                        <Button variant="ghost" size="sm" onClick={() => setEffortChoice("inherit")}>
                                            恢复继承
                                        </Button>
                                    )}
                                </div>
                            </div>
                        </div>
                    </section>

                    <section className="space-y-2">
                        <div className="flex flex-wrap items-center justify-between gap-2">
                            <div>
                                <h3 className="text-[12px] font-medium text-[var(--fg)]">工具确认</h3>
                                <p className="mt-0.5 text-[11px] leading-4 text-[var(--fg-muted)]">
                                    未覆盖项继承全局设置；{overrideCount > 0 ? `当前有 ${overrideCount} 项会话覆盖` : "当前全部继承全局"}
                                </p>
                            </div>
                            <div className="w-full sm:w-[180px]">
                                <SearchInput
                                    value={toolQuery}
                                    onChange={event => setToolQuery(event.target.value)}
                                    onClear={() => setToolQuery("")}
                                    placeholder="搜索工具"
                                    aria-label="搜索会话工具"
                                    className="h-9 sm:h-8"
                                />
                            </div>
                        </div>
                        {tools.length === 0 ? (
                            <EmptyHint text="暂无可用工具"/>
                        ) : filteredTools.length === 0 ? (
                            <EmptyHint text="没有匹配的工具"/>
                        ) : (
                            <div className="divide-y divide-[var(--border)] overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)]">
                                {filteredTools.map(tool => {
                                    const overridden = Object.prototype.hasOwnProperty.call(toolOverrides, tool.name);
                                    const effective = overridden ? toolOverrides[tool.name] : tool.requiresConfirmation;
                                    return (
                                        <div key={tool.name} className="flex items-center gap-2.5 px-3 py-2.5">
                                            <div className="min-w-0 flex-1">
                                                <div className="flex flex-wrap items-center gap-1.5">
                                                    <span className="truncate font-mono text-[12px] font-medium text-[var(--fg)]">
                                                        {tool.name}
                                                    </span>
                                                    {overridden ? (
                                                        <SettingsTag tone="accent">会话覆盖</SettingsTag>
                                                    ) : (
                                                        <SettingsTag>继承全局</SettingsTag>
                                                    )}
                                                </div>
                                                {tool.description && (
                                                    <div className="mt-0.5 truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                                                        {tool.description}
                                                    </div>
                                                )}
                                            </div>
                                            {overridden && (
                                                <button
                                                    type="button"
                                                    aria-label={`恢复 ${tool.name} 继承全局默认`}
                                                    onClick={() => resetTool(tool.name)}
                                                    className="shrink-0 text-[10px] text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                                >
                                                    恢复继承
                                                </button>
                                            )}
                                            <Switch
                                                checked={effective}
                                                onChange={() => toggleTool(tool.name)}
                                                ariaLabel={`${tool.name} 调用前确认`}
                                                label
                                            />
                                        </div>
                                    );
                                })}
                            </div>
                        )}
                    </section>

                    <section className="space-y-2">
                        <div>
                            <h3 className="text-[12px] font-medium text-[var(--fg)]">会话权限规则</h3>
                            <p className="mt-0.5 text-[11px] leading-4 text-[var(--fg-muted)]">
                                会话规则追加在全局规则之后，命中时优先于工具确认开关。
                            </p>
                        </div>
                        {sessionId && settingsApi ? (
                            <>
                                {globalPermissionRules.length > 0 && (
                                    <div className="rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] px-3 py-2">
                                        <div className="mb-1 text-[10px] font-medium text-[var(--fg-muted)]">
                                            全局继承规则（{globalPermissionRules.length}）
                                        </div>
                                        <div className="flex flex-wrap gap-1.5">
                                            {globalPermissionRules.map((rule, index) => (
                                                <span
                                                    key={`${rule.tool}:${rule.resource}:${index}`}
                                                    className="inline-flex items-center gap-1 rounded-[4px] border border-[var(--border)] bg-[var(--bg-surface)] px-1.5 py-0.5 font-mono text-[10px] text-[var(--fg-muted)]"
                                                >
                                                    {rule.tool}:{rule.resource}:{PERMISSION_EFFECT_LABELS[rule.effect]}
                                                </span>
                                            ))}
                                        </div>
                                    </div>
                                )}
                                <PermissionRulesEditor
                                    rules={permissionRules}
                                    toolNames={tools.map(tool => tool.name)}
                                    disabled={saving}
                                    onChange={setPermissionRules}
                                />
                            </>
                        ) : (
                            <SettingsNotice message="保存会话后可为该会话追加权限规则。"/>
                        )}
                    </section>
                </div>
            )}
        </Dialog>
    );
}


function sameBooleanMap(left: Record<string, boolean>, right: Record<string, boolean>): boolean {
    const leftKeys = Object.keys(left).sort();
    const rightKeys = Object.keys(right).sort();
    if (leftKeys.length !== rightKeys.length) {
        return false;
    }
    return leftKeys.every((key, index) => key === rightKeys[index] && left[key] === right[key]);
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
