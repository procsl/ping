import { useEffect, useMemo, useState } from "react";
import type { ConfigApi, ToolConfigView } from "../../../sdk";
import { toolToggleUpdate } from "../../settingsUi";
import { ChevronDownIcon } from "../../icons";
import { EmptyHint, SearchInput, Switch } from "../../ui";
import { SettingsError, SettingsHeader, SettingsNotice } from "../SettingsShell";

type Props = {
    api: ConfigApi;
};

export default function ToolsPanel({api}: Props) {
    const [tools, setTools] = useState<ToolConfigView[]>([]);
    const [query, setQuery] = useState("");
    const [expanded, setExpanded] = useState<string | null>(null);
    const [savingTool, setSavingTool] = useState<string | null>(null);
    const [loading, setLoading] = useState(true);
    const [error, setError] = useState("");
    const [notice, setNotice] = useState("");

    useEffect(() => {
        let cancelled = false;
        setLoading(true);
        setError("");
        void api.findTools()
            .then(list => {
                if (!cancelled) {
                    setTools(list);
                }
            })
            .catch(cause => {
                if (!cancelled) {
                    setError(messageOf(cause));
                }
            })
            .finally(() => {
                if (!cancelled) {
                    setLoading(false);
                }
            });
        return () => {
            cancelled = true;
        };
    }, [api]);

    const filtered = useMemo(() => {
        const keyword = query.trim().toLowerCase();
        if (!keyword) {
            return tools;
        }
        return tools.filter(tool =>
            tool.name.toLowerCase().includes(keyword)
            || tool.description.toLowerCase().includes(keyword));
    }, [query, tools]);

    const toggleTool = async (tool: ToolConfigView) => {
        if (savingTool) {
            return;
        }
        const previous = tools;
        const next = tools.map(item => item.name === tool.name
            ? {...item, requiresConfirmation: !item.requiresConfirmation}
            : item);
        setTools(next);
        setError("");
        setNotice("");
        setSavingTool(tool.name);
        try {
            const updated = await api.updateTools(toolToggleUpdate(tool));
            setTools(updated);
            setNotice(`${tool.name} 已更新为${updated.find(item => item.name === tool.name)?.requiresConfirmation ? "调用前确认" : "自动同意"}`);
        } catch (cause) {
            setTools(previous);
            setError(messageOf(cause));
        } finally {
            setSavingTool(null);
        }
    };

    return (
        <div>
            <SettingsHeader
                title="工具"
                description="全局控制工具调用前是否需要确认；开关即时保存，会话可单独覆盖。"
            />
            <SettingsError message={error} onDismiss={() => setError("")}/>
            <div className="space-y-3">
                <div className="flex items-center gap-2">
                    <SearchInput
                        value={query}
                        onChange={event => setQuery(event.target.value)}
                        onClear={() => setQuery("")}
                        placeholder="搜索工具名称或描述"
                        aria-label="搜索工具"
                    />
                    <span className="shrink-0 text-[10px] text-[var(--fg-muted)]">
                        {filtered.length}/{tools.length}
                    </span>
                </div>

                {loading ? (
                    <div className="py-10 text-center text-[12px] text-[var(--fg-muted)]">加载中...</div>
                ) : filtered.length === 0 ? (
                    <EmptyHint text={tools.length === 0 ? "暂无可用工具" : "没有匹配的工具"}/>
                ) : (
                    <div className="divide-y divide-[var(--border)] overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)]">
                        {filtered.map(tool => {
                            const isExpanded = expanded === tool.name;
                            const customized = tool.requiresConfirmation !== tool.defaultRequiresConfirmation;
                            return (
                                <div key={tool.name}>
                                    <div className="flex items-center gap-2 px-3 py-2.5">
                                        <button
                                            type="button"
                                            aria-expanded={isExpanded}
                                            onClick={() => setExpanded(isExpanded ? null : tool.name)}
                                            className="flex h-7 w-7 shrink-0 items-center justify-center rounded-[6px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                                            aria-label={`${isExpanded ? "收起" : "展开"} ${tool.name} 描述`}
                                        >
                                            <ChevronDownIcon className={`h-3.5 w-3.5 transition-transform ${isExpanded ? "rotate-180" : ""}`}/>
                                        </button>
                                        <div className="min-w-0 flex-1">
                                            <div className="flex flex-wrap items-center gap-1.5">
                                                <span className="truncate font-mono text-[12px] font-medium text-[var(--fg)]">
                                                    {tool.name}
                                                </span>
                                                {customized ? (
                                                    <span className="ui-badge border-[var(--ring)] text-[var(--accent)]">已自定义</span>
                                                ) : (
                                                    <span className="ui-badge">默认</span>
                                                )}
                                                {tool.defaultRequiresConfirmation && (
                                                    <span className="ui-badge">默认确认</span>
                                                )}
                                            </div>
                                            {!isExpanded && tool.description && (
                                                <div className="mt-0.5 truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                                                    {tool.description}
                                                </div>
                                            )}
                                        </div>
                                        <div className="flex shrink-0 items-center gap-2">
                                            <span className="hidden text-[10px] text-[var(--fg-muted)] sm:inline">
                                                {savingTool === tool.name
                                                    ? "保存中..."
                                                    : tool.requiresConfirmation ? "调用前确认" : "自动同意"}
                                            </span>
                                            <Switch
                                                checked={tool.requiresConfirmation}
                                                onChange={() => void toggleTool(tool)}
                                                ariaLabel={`${tool.name} 调用前确认`}
                                                disabled={savingTool !== null}
                                            />
                                        </div>
                                    </div>
                                    {isExpanded && (
                                        <div className="border-t border-[var(--border)] bg-[var(--bg-deep)] px-3 py-2.5 pl-10 text-[11px] leading-5 text-[var(--fg-muted)]">
                                            {tool.description || "该工具没有提供描述。"}
                                            <div className="mt-1 text-[10px] text-[var(--fg-faint)]">
                                                默认行为：{tool.defaultRequiresConfirmation ? "调用前确认" : "自动同意"}
                                            </div>
                                        </div>
                                    )}
                                </div>
                            );
                        })}
                    </div>
                )}
                {notice && <SettingsNotice tone="success" message={notice}/>}
            </div>
        </div>
    );
}

function messageOf(cause: unknown): string {
    return cause instanceof Error ? cause.message : String(cause);
}
