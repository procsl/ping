import { useRef, useState } from "react";
import type { AgentConfigView } from "../sdk";
import AgentAvatar from "./AgentAvatar";
import { CheckIcon, ChevronDownIcon } from "./icons";
import { Popover } from "./ui";

type Props = {
    agents: AgentConfigView[];
    value: number | null;
    onChange: (agentId: number) => void;
};

export default function AgentSelect({ agents, value, onChange }: Props) {
    const [open, setOpen] = useState(false);
    const rootRef = useRef<HTMLDivElement>(null);
    const selected = agents.find(item => item.id === value);

    return (
        <div ref={rootRef} className="relative min-w-0 shrink-0">
            <button
                type="button"
                aria-label="选择 Agent"
                title="切换 Agent"
                aria-haspopup="listbox"
                aria-expanded={open}
                onClick={() => setOpen(prev => !prev)}
                className={`inline-flex h-8 max-w-[96px] items-center gap-1 rounded-[6px] px-1.5 text-[11px] transition-colors sm:max-w-[150px] sm:px-2 sm:text-[12px] ${
                    open
                        ? "bg-[var(--fill-soft)] text-[var(--fg)]"
                        : "text-[var(--fg)] hover:bg-[var(--fill-soft)]"
                }`}
            >
                <span className="truncate">{selected?.name ?? "默认 Agent"}</span>
                <ChevronDownIcon className={`h-3 w-3 shrink-0 text-[var(--fg-faint)] transition-transform ${open ? "rotate-180" : ""}`} />
            </button>
            <Popover
                open={open}
                onClose={() => setOpen(false)}
                anchorRef={rootRef}
                placement="top-start"
                minWidth={208}
                role="listbox"
                ariaLabel="Agent 列表"
                className="max-h-72 overflow-y-auto p-1"
            >
                {agents.length === 0 && (
                    <div className="px-2.5 py-3 text-center text-[11px] text-[var(--fg-muted)]">暂无可用 Agent</div>
                )}
                {agents.map(agent => {
                    const active = agent.id === value;
                    return (
                        <button
                            key={agent.id}
                            type="button"
                            role="option"
                            aria-selected={active}
                            onClick={() => {
                                onChange(agent.id);
                                setOpen(false);
                            }}
                            className="ui-menu-item"
                        >
                            <span className="flex h-5 w-5 shrink-0 items-center justify-center overflow-hidden rounded-[4px] border border-[var(--border)]">
                                <AgentAvatar agent={agent} />
                            </span>
                            <span className="min-w-0 flex-1">
                                <span className={`block truncate text-[12px] leading-4 ${active ? "font-medium" : ""}`}>
                                    {agent.name}
                                </span>
                            </span>
                            {agent.defaultAgent && <span className="text-[10px] text-[var(--fg-faint)]">默认</span>}
                            {active && <CheckIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg)]" />}
                        </button>
                    );
                })}
            </Popover>
        </div>
    );
}
