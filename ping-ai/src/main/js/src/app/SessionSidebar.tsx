import { memo, useState } from "react";
import type { AgentConfigView, SessionView } from "../sdk";
import {
    CloseIcon,
    MessageIcon,
    PlusIcon,
    SearchIcon,
    SettingsIcon,
    TrashIcon,
} from "./icons";
import AgentAvatar from "./AgentAvatar";

type Props = {
    sessions: SessionView[];
    agent: AgentConfigView | null;
    agents: AgentConfigView[];
    currentId: string | null;
    open: boolean;
    onClose: () => void;
    onSelect: (id: string) => void;
    onCreate: () => void;
    onDelete: (id: string) => void;
    onSelectAgent: (id: number) => void;
    onOpenSettings: () => void;
};

type SessionGroup = {
    label: string;
    items: SessionView[];
};

function groupSessions(sessions: SessionView[]): SessionGroup[] {
    const now = new Date();
    const startOfToday = new Date(
        now.getFullYear(),
        now.getMonth(),
        now.getDate(),
    ).getTime();
    const day = 24 * 60 * 60 * 1000;
    const groups: SessionGroup[] = [
        {label: "今天", items: []},
        {label: "昨天", items: []},
        {label: "7 天内", items: []},
        {label: "30 天内", items: []},
        {label: "更早", items: []},
    ];
    for (const session of sessions) {
        const time = new Date(session.createdAt).getTime();
        if (Number.isNaN(time) || time >= startOfToday) {
            groups[0].items.push(session);
        } else if (time >= startOfToday - day) {
            groups[1].items.push(session);
        } else if (time >= startOfToday - 7 * day) {
            groups[2].items.push(session);
        } else if (time >= startOfToday - 30 * day) {
            groups[3].items.push(session);
        } else {
            groups[4].items.push(session);
        }
    }
    return groups;
}

function SessionSidebar({
    sessions,
    agent,
    agents,
    currentId,
    open,
    onClose,
    onSelect,
    onCreate,
    onDelete,
    onSelectAgent,
    onOpenSettings,
}: Props) {
    const [query, setQuery] = useState("");
    const keyword = query.trim().toLowerCase();
    const visible = keyword
        ? sessions.filter(session =>
            (session.title || "新会话").toLowerCase().includes(keyword))
        : sessions;
    const groups = groupSessions(visible);

    const content = (
        <>
            <div className="flex items-center gap-2.5 px-2 pb-3 pt-2">
                <div className="flex h-7 w-7 shrink-0 items-center justify-center overflow-hidden rounded-[6px] border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg-muted)]">
                    <AgentAvatar agent={agent} iconClassName="h-3.5 w-3.5"/>
                </div>
                <div className="min-w-0 flex-1">
                    <div className="truncate text-[13px] font-medium leading-5 text-[var(--fg)]">
                        {agent?.name ?? "Ping Agent"}
                    </div>
                    <div className="truncate text-[11px] leading-4 text-[var(--fg-muted)]">
                        Agent 工作台
                    </div>
                </div>
                <button
                    type="button"
                    aria-label="关闭会话列表"
                    onClick={onClose}
                    className="flex h-9 w-9 items-center justify-center rounded-[6px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95 md:hidden"
                >
                    <CloseIcon className="h-4 w-4"/>
                </button>
            </div>

            <button
                type="button"
                onClick={onCreate}
                className="mx-2 flex h-9 shrink-0 items-center justify-center gap-1.5 rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 text-[13px] font-medium text-[var(--fg)] transition-colors duration-150 hover:bg-[var(--fill-soft)] active:scale-[0.99]"
            >
                <PlusIcon className="h-3.5 w-3.5"/>
                新建会话
            </button>

            <div className="mx-2 mt-2 flex h-9 shrink-0 items-center gap-2 rounded-[8px] border border-[var(--border)] bg-[var(--bg-surface)] px-2.5 text-[var(--fg-muted)] transition-colors focus-within:border-[var(--ring)]">
                <SearchIcon className="h-3.5 w-3.5 shrink-0"/>
                <input
                    value={query}
                    onChange={event => setQuery(event.target.value)}
                    placeholder="搜索会话"
                    enterKeyHint="search"
                    className="min-w-0 flex-1 bg-transparent text-base text-[var(--fg)] outline-none placeholder:text-[var(--fg-faint)] sm:text-[12px]"
                />
                {query && (
                    <button
                        type="button"
                        aria-label="清空搜索"
                        onClick={() => setQuery("")}
                        className="flex h-7 w-7 shrink-0 items-center justify-center rounded-[6px] text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                    >
                        <CloseIcon className="h-3 w-3"/>
                    </button>
                )}
            </div>

            <div className="flex items-center justify-between px-3 pb-0.5 pt-4 text-[10px] font-medium uppercase tracking-[0.12em] text-[var(--fg-muted)]">
                <span>最近会话</span>
                {sessions.length > 0 && (
                    <span className="font-normal tracking-normal text-[var(--fg-faint)]">
                        {sessions.length}
                    </span>
                )}
            </div>

            <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto overscroll-contain px-1.5 pb-2">
                {groups.map(group => group.items.length > 0 && (
                    <div key={group.label} className="mb-1">
                        <div className="px-2.5 pb-1 pt-2.5 text-[10px] font-medium uppercase tracking-[0.1em] text-[var(--fg-faint)]">
                            {group.label}
                        </div>
                        {group.items.map(session => (
                            <SessionItem
                                key={session.id}
                                session={session}
                                active={session.id === currentId}
                                onSelect={() => onSelect(session.id)}
                                onDelete={() => onDelete(session.id)}
                            />
                        ))}
                    </div>
                ))}

                {sessions.length > 0 && visible.length === 0 && (
                    <div className="px-3 py-10 text-center text-[12px] text-[var(--fg-muted)]">
                        没有匹配的会话
                    </div>
                )}

                {sessions.length === 0 && (
                    <div className="flex flex-col items-center px-3 py-10 text-center">
                        <span className="flex h-8 w-8 items-center justify-center rounded-[6px] bg-[var(--fill-soft)] text-[var(--fg-muted)]">
                            <MessageIcon className="h-4 w-4"/>
                        </span>
                        <span className="mt-2.5 text-[12px] text-[var(--fg-muted)]">还没有会话</span>
                        <span className="mt-1 text-[11px] text-[var(--fg-faint)]">
                            点击上方按钮开始第一次对话
                        </span>
                    </div>
                )}
            </div>

            <div className="mt-auto border-t border-[var(--border)] p-2">
                <div className="flex items-center gap-2 px-1.5 py-1">
                    <span className="flex h-6 w-6 shrink-0 items-center justify-center overflow-hidden rounded-[5px] border border-[var(--border)] bg-[var(--fill-soft)] text-[var(--fg-muted)]">
                        <AgentAvatar agent={agent} iconClassName="h-3 w-3"/>
                    </span>
                    <div className="min-w-0 flex-1">
                        {agents.length > 1 ? (
                            <select
                                aria-label="选择 Agent"
                                value={agent?.id ?? ""}
                                onChange={event => onSelectAgent(Number(event.target.value))}
                                className="w-full truncate rounded-[4px] bg-transparent text-[11px] font-medium text-[var(--fg)] outline-none"
                            >
                                {agents.map(item => (
                                    <option key={item.id} value={item.id}>
                                        {item.name}
                                    </option>
                                ))}
                            </select>
                        ) : (
                            <div className="truncate text-[11px] font-medium text-[var(--fg)]">
                                {agent?.name ?? "未配置 Agent"}
                            </div>
                        )}
                        <div className="truncate text-[10px] text-[var(--fg-muted)]">
                            新建会话使用当前 Agent
                        </div>
                    </div>
                    <button
                        type="button"
                        aria-label="打开全局配置"
                        title="全局配置：模型、Agent、工具确认"
                        onClick={() => {
                            onClose();
                            onOpenSettings();
                        }}
                        className="ml-auto flex h-8 w-8 shrink-0 items-center justify-center rounded-[6px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95"
                    >
                        <SettingsIcon className="h-3.5 w-3.5"/>
                    </button>
                </div>
            </div>
        </>
    );

    return (
        <>
            <aside className="hidden w-[240px] shrink-0 flex-col bg-transparent px-1 py-1 md:flex">
                {content}
            </aside>

            {open && (
                <div
                    className="fixed inset-0 z-40 md:hidden"
                    role="dialog"
                    aria-modal="true"
                    aria-label="会话列表"
                >
                    <button
                        type="button"
                        aria-label="关闭会话列表"
                        className="absolute inset-0 bg-black/20 backdrop-blur-sm"
                        onClick={onClose}
                    />
                    <aside className="animate-drawer-in absolute inset-y-0 left-0 flex w-[86vw] max-w-[280px] flex-col overscroll-contain border-r border-[var(--border)] bg-[var(--bg-deep)] pb-[env(safe-area-inset-bottom)] pt-[env(safe-area-inset-top)] shadow-[var(--shadow)]">
                        {content}
                    </aside>
                </div>
            )}
        </>
    );
}

function SessionItem({
    session,
    active,
    onSelect,
    onDelete,
}: {
    session: SessionView;
    active: boolean;
    onSelect: () => void;
    onDelete: () => void;
}) {
    const title = session.title || "新会话";
    return (
        <div className={`group relative mb-0.5 flex items-center rounded-[6px] transition-colors duration-150 ${
            active
                ? "bg-[var(--fill-soft)] text-[var(--fg)]"
                : "text-[var(--fg-muted)] hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
        }`}>
            <button
                type="button"
                onClick={onSelect}
                className="flex min-h-9 min-w-0 flex-1 items-center gap-2 px-2 py-1.5 text-left"
            >
                <MessageIcon className={`h-3.5 w-3.5 shrink-0 ${
                    active ? "text-[var(--fg)]" : "text-[var(--fg-faint)]"
                }`}/>
                <span className="min-w-0 flex-1">
                    <span className={`block truncate text-[12.5px] leading-[18px] ${
                        active ? "font-medium text-[var(--fg)]" : ""
                    }`}>
                        {title}
                    </span>
                    <span className="block truncate text-[10px] leading-[14px] text-[var(--fg-faint)]">
                        {formatSessionTime(session.createdAt)}
                    </span>
                </span>
            </button>
            <button
                type="button"
                aria-label="删除会话"
                onClick={onDelete}
                className="mr-1 flex h-9 w-9 shrink-0 items-center justify-center rounded-[6px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill)] hover:text-[var(--danger-fg)] active:scale-95 md:h-7 md:w-7 md:opacity-0 md:group-hover:opacity-100 md:focus:opacity-100"
            >
                <TrashIcon className="h-3.5 w-3.5"/>
            </button>
        </div>
    );
}

function formatSessionTime(value: string): string {
    const date = new Date(value);
    if (Number.isNaN(date.getTime())) {
        return "最近";
    }
    const now = new Date();
    const sameDay = date.toDateString() === now.toDateString();
    if (sameDay) {
        return date.toLocaleTimeString("zh-CN", {
            hour: "2-digit",
            minute: "2-digit",
        });
    }
    return date.toLocaleDateString("zh-CN", {
        month: "numeric",
        day: "numeric",
    });
}

export default memo(SessionSidebar);
