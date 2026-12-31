import { useState } from "react";
import { CheckIcon, CloseIcon, EditIcon, PlusIcon, TrashIcon } from "../icons";
import { Button, IconButton } from "../ui";
import {
    PERMISSION_EFFECT_LABELS,
    normalizePermissionRule,
    removePermissionRule,
    type PermissionEffect,
    type PermissionRuleView,
} from "./settingsModel";
import { SETTINGS_INPUT_CLASS, SettingsCard, SettingsEmpty } from "./SettingsShell";

type Props = {
    rules: PermissionRuleView[];
    toolNames?: string[];
    disabled?: boolean;
    onChange: (rules: PermissionRuleView[]) => void;
};

type ComposeState = {
    index: number | null;
    tool: string;
    resource: string;
    effect: PermissionEffect;
};

const EMPTY_COMPOSE: ComposeState = {
    index: null,
    tool: "",
    resource: "",
    effect: "ask",
};

const EFFECT_OPTIONS: PermissionEffect[] = ["allow", "ask", "deny"];

export default function PermissionRulesEditor({rules, toolNames = [], disabled = false, onChange}: Props) {
    const [compose, setCompose] = useState<ComposeState | null>(null);
    const [formError, setFormError] = useState("");

    const startCreate = () => {
        setFormError("");
        setCompose({...EMPTY_COMPOSE});
    };

    const startEdit = (rule: PermissionRuleView, index: number) => {
        setFormError("");
        setCompose({
            index,
            tool: rule.tool,
            resource: rule.resource,
            effect: rule.effect,
        });
    };

    const commit = () => {
        if (!compose) {
            return;
        }
        try {
            const normalized = normalizePermissionRule({
                tool: compose.tool,
                resource: compose.resource,
                effect: compose.effect,
            });
            const next = [...rules];
            if (compose.index !== null && compose.index >= 0 && compose.index < next.length) {
                next[compose.index] = normalized;
            } else {
                next.push(normalized);
            }
            onChange(next);
            setCompose(null);
            setFormError("");
        } catch (cause) {
            setFormError(cause instanceof Error ? cause.message : String(cause));
        }
    };

    const remove = (index: number) => {
        onChange(removePermissionRule(rules, index));
        if (compose?.index === index) {
            setCompose(null);
        }
    };

    return (
        <div className="space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
                <div className="text-[11px] leading-4 text-[var(--fg-muted)]">
                    规则按顺序匹配，后者覆盖前者；通配符支持 * 与 ?。
                </div>
                <Button variant="secondary" size="sm" onClick={startCreate} disabled={disabled || compose !== null}>
                    <PlusIcon className="h-3.5 w-3.5"/>
                    添加规则
                </Button>
            </div>

            {compose && (
                <form
                    onSubmit={event => {
                        event.preventDefault();
                        commit();
                    }}
                    className="rounded-[10px] border border-[var(--ring)] bg-[var(--bg-deep)] p-3"
                >
                    <div className="mb-2.5 flex items-center justify-between gap-2">
                        <span className="text-[12px] font-medium text-[var(--fg)]">
                            {compose.index === null ? "新增权限规则" : "编辑权限规则"}
                        </span>
                        <IconButton
                            size="sm"
                            aria-label="取消规则编辑"
                            onClick={() => {
                                setCompose(null);
                                setFormError("");
                            }}
                        >
                            <CloseIcon className="h-3.5 w-3.5"/>
                        </IconButton>
                    </div>
                    <div className="grid gap-2.5 sm:grid-cols-[1fr_1.4fr_auto]">
                        <label>
                            <span className="mb-1.5 block text-[11px] font-medium text-[var(--fg-muted)]">工具</span>
                            <input
                                className={SETTINGS_INPUT_CLASS}
                                aria-label="规则工具"
                                list="permission-tool-names"
                                value={compose.tool}
                                placeholder="* 或 shell"
                                onChange={event => setCompose({...compose, tool: event.target.value})}
                            />
                        </label>
                        <label>
                            <span className="mb-1.5 block text-[11px] font-medium text-[var(--fg-muted)]">资源</span>
                            <input
                                className={SETTINGS_INPUT_CLASS}
                                aria-label="规则资源"
                                value={compose.resource}
                                placeholder="* 或 git *"
                                onChange={event => setCompose({...compose, resource: event.target.value})}
                            />
                        </label>
                        <div>
                            <span className="mb-1.5 block text-[11px] font-medium text-[var(--fg-muted)]">动作</span>
                            <div className="flex h-9 items-center gap-1 rounded-[8px] bg-[var(--fill-soft)] p-1 sm:h-8">
                                {EFFECT_OPTIONS.map(effect => {
                                    const active = compose.effect === effect;
                                    return (
                                        <button
                                            key={effect}
                                            type="button"
                                            aria-pressed={active}
                                            onClick={() => setCompose({...compose, effect})}
                                            className={`h-full min-w-[44px] rounded-[6px] px-2 text-[11px] transition-colors ${
                                                active
                                                    ? "bg-[var(--bg-surface)] font-medium text-[var(--fg)] shadow-sm"
                                                    : "text-[var(--fg-muted)] hover:text-[var(--fg)]"
                                            }`}
                                        >
                                            {PERMISSION_EFFECT_LABELS[effect]}
                                        </button>
                                    );
                                })}
                            </div>
                        </div>
                    </div>
                    {formError && (
                        <div role="alert" className="mt-2 text-[11px] text-[var(--danger-fg)]">{formError}</div>
                    )}
                    <div className="mt-3 flex items-center justify-end gap-2">
                        <Button
                            variant="ghost"
                            size="sm"
                            onClick={() => {
                                setCompose(null);
                                setFormError("");
                            }}
                        >
                            取消
                        </Button>
                        <Button type="submit" variant="primary" size="sm">
                            <CheckIcon className="h-3.5 w-3.5"/>
                            {compose.index === null ? "添加规则" : "更新规则"}
                        </Button>
                    </div>
                    {toolNames.length > 0 && (
                        <datalist id="permission-tool-names">
                            {toolNames.map(name => <option key={name} value={name}/>)}
                        </datalist>
                    )}
                </form>
            )}

            {rules.length === 0 ? (
                <SettingsEmpty text="还没有权限规则；未匹配规则时会回退到工具确认开关。"/>
            ) : (
                <SettingsCard>
                    <div className="divide-y divide-[var(--border)]">
                        {rules.map((rule, index) => (
                            <div key={`${rule.tool}:${rule.resource}:${index}`} className="flex items-center gap-2 px-3 py-2.5">
                                <EffectBadge effect={rule.effect}/>
                                <div className="min-w-0 flex-1">
                                    <div className="truncate font-mono text-[12px] text-[var(--fg)]">
                                        {rule.tool}
                                    </div>
                                    <div className="truncate font-mono text-[10px] leading-4 text-[var(--fg-muted)]">
                                        {rule.resource}
                                    </div>
                                </div>
                                <IconButton
                                    size="sm"
                                    aria-label={`编辑规则 ${rule.tool} ${rule.resource}`}
                                    title="编辑规则"
                                    disabled={disabled}
                                    onClick={() => startEdit(rule, index)}
                                >
                                    <EditIcon className="h-3.5 w-3.5"/>
                                </IconButton>
                                <IconButton
                                    size="sm"
                                    tone="danger"
                                    aria-label={`删除规则 ${rule.tool} ${rule.resource}`}
                                    title="删除规则"
                                    disabled={disabled}
                                    onClick={() => remove(index)}
                                >
                                    <TrashIcon className="h-3.5 w-3.5"/>
                                </IconButton>
                            </div>
                        ))}
                    </div>
                </SettingsCard>
            )}
        </div>
    );
}

function EffectBadge({effect}: {effect: PermissionEffect}) {
    const className = effect === "allow"
        ? "border-[var(--success-border)] bg-[var(--success-bg)] text-[var(--success-fg)]"
        : effect === "deny"
            ? "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]"
            : "border-[var(--warning-border)] bg-[var(--warning-bg)] text-[var(--warning-fg)]";
    return (
        <span className={`inline-flex w-[42px] shrink-0 items-center justify-center rounded-[4px] border px-1 py-0.5 text-[10px] font-medium leading-3 ${className}`}>
            {PERMISSION_EFFECT_LABELS[effect]}
        </span>
    );
}
