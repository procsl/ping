import { useEffect, useMemo, useState } from "react";
import type { ConfigApi, SettingsApi, ToolConfigView } from "../../../sdk";
import PermissionRulesEditor from "../PermissionRulesEditor";
import {
    GLOBAL_SCOPE,
    SETTING_KEYS,
    parsePermissionRules,
    samePermissionRules,
    serializePermissionRules,
    type PermissionRuleView,
} from "../settingsModel";
import {
    SettingsError,
    SettingsHeader,
    SettingsNotice,
    SettingsSaveBar,
} from "../SettingsShell";

type Props = {
    settingsApi: SettingsApi;
    configApi?: ConfigApi;
};

export default function PermissionsPanel({settingsApi, configApi}: Props) {
    const [rules, setRules] = useState<PermissionRuleView[]>([]);
    const [stored, setStored] = useState<PermissionRuleView[]>([]);
    const [tools, setTools] = useState<ToolConfigView[]>([]);
    const [loading, setLoading] = useState(true);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");

    const load = async () => {
        setLoading(true);
        setError("");
        try {
            const values = await settingsApi.findValues(GLOBAL_SCOPE);
            const next = parsePermissionRules(values.values[SETTING_KEYS.permissionRules]);
            setRules(next);
            setStored(next);
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setLoading(false);
        }
    };

    useEffect(() => {
        void load();
    }, [settingsApi]);

    useEffect(() => {
        if (!configApi) {
            return;
        }
        let cancelled = false;
        void configApi.findTools()
            .then(list => {
                if (!cancelled) {
                    setTools(list);
                }
            })
            .catch(() => undefined);
        return () => {
            cancelled = true;
        };
    }, [configApi]);

    const dirty = useMemo(() => !samePermissionRules(rules, stored), [rules, stored]);

    const save = async () => {
        if (!dirty || saving) {
            return;
        }
        setSaving(true);
        setError("");
        setNotice("");
        try {
            const normalized = serializePermissionRules(rules);
            if (normalized.length === 0) {
                await settingsApi.deleteValue(GLOBAL_SCOPE, SETTING_KEYS.permissionRules);
            } else {
                await settingsApi.putValue(GLOBAL_SCOPE, SETTING_KEYS.permissionRules, normalized);
            }
            setRules(normalized);
            setStored(normalized);
            setNotice("全局权限规则已保存");
        } catch (cause) {
            setError(messageOf(cause));
        } finally {
            setSaving(false);
        }
    };

    return (
        <div>
            <SettingsHeader
                title="权限"
                description="管理全局 permissions.rules：规则命中时优先于工具确认开关，支持 allow / ask / deny。"
            />
            <div className="space-y-3">
                <SettingsError message={error} onDismiss={() => setError("")}/>
                {loading ? (
                    <div className="py-10 text-center text-[12px] text-[var(--fg-muted)]">正在加载权限规则...</div>
                ) : (
                    <PermissionRulesEditor
                        rules={rules}
                        toolNames={tools.map(item => item.name)}
                        disabled={saving}
                        onChange={next => {
                            setRules(next);
                            setNotice("");
                        }}
                    />
                )}
                {notice && <SettingsNotice tone="success" message={notice}/>}
                <SettingsSaveBar
                    dirty={dirty}
                    saving={saving}
                    onSave={() => void save()}
                    onReset={() => {
                        setRules(stored);
                        setError("");
                    }}
                    saveLabel="保存权限规则"
                />
            </div>
        </div>
    );
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
