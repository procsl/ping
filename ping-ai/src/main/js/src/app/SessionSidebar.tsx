import { memo, useRef, useState } from "react";
import {
    ThreadListItemPrimitive,
    ThreadListPrimitive,
    useAui,
    useAuiState,
} from "@assistant-ui/react";
import type { AgentConfigView } from "../sdk";
import {
    CloseIcon,
    EditIcon,
    MessageIcon,
    PlusIcon,
    SettingsIcon,
    TrashIcon,
} from "./icons";
import AgentAvatar from "./AgentAvatar";
import { buttonClassName, iconButtonClassName, SearchInput } from "./ui";

type Props = {
    agent: AgentConfigView | null;
    agents: AgentConfigView[];
    open: boolean;
    onClose: () => void;
    onCreate: () => void;
    onDeleteRequest: (target: {id: string; title: string}) => void;
    onSelectAgent: (id: number) => void;
    onOpenSettings: () => void;
};

type RowProps = {
    filter: string;
    onNavigate: () => void;
    onDeleteRequest: (target: {id: string; title: string}) => void;
};

function SessionSidebar({
    agent,
    agents,
    open,
    onClose,
    onCreate,
    onDeleteRequest,
    onSelectAgent,
    onOpenSettings,
}: Props) {
    const [query, setQuery] = useState("");
    const rowProps = {
        filter: query,
        onNavigate: onClose,
        onDeleteRequest,
    };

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
                    className={`${iconButtonClassName("md")} md:hidden`}
                >
                    <CloseIcon className="h-4 w-4"/>
                </button>
            </div>

            <button
                type="button"
                onClick={onCreate}
                className={`${buttonClassName("secondary", "md")} mx-2 !h-9`}
            >
                <PlusIcon className="h-3.5 w-3.5"/>
                新建会话
            </button>

            <SearchInput
                value={query}
                onChange={event => setQuery(event.target.value)}
                onClear={() => setQuery("")}
                placeholder="搜索会话"
                enterKeyHint="search"
                className="mx-2 mt-2 !w-auto bg-[var(--bg-surface)]"
            />

            <div className="flex items-center justify-between px-3 pb-0.5 pt-4 text-[10px] font-medium uppercase tracking-[0.12em] text-[var(--fg-muted)]">
                <span>最近会话</span>
            </div>

            <ThreadListPrimitive.Root className="scrollbar-thin min-h-0 flex-1 overflow-y-auto overscroll-contain px-1.5 pb-2">
                <ThreadListPrimitive.Items>
                    {() => <SidebarThreadRow {...rowProps}/>}
                </ThreadListPrimitive.Items>
            </ThreadListPrimitive.Root>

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
                        className={`${iconButtonClassName("sm")} ml-auto`}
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
                        className="absolute inset-0 bg-[var(--overlay-bg)] backdrop-blur-sm"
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

function SidebarThreadRow({filter, onNavigate, onDeleteRequest}: RowProps) {
    const aui = useAui();
    const id = useAuiState(s => s.threadListItem.id);
    const title = useAuiState(s => s.threadListItem.title);
    const status = useAuiState(s => s.threadListItem.status);
    const lastMessageAt = useAuiState(s => s.threadListItem.lastMessageAt);
    const [editing, setEditing] = useState(false);
    const [draft, setDraft] = useState("");
    const closedRef = useRef(false);

    const displayTitle = title || "新会话";
    const keyword = filter.trim().toLowerCase();
    if (keyword && !displayTitle.toLowerCase().includes(keyword)) {
        return null;
    }

    const startEdit = () => {
        closedRef.current = false;
        setDraft(displayTitle);
        setEditing(true);
    };

    const commitEdit = () => {
        if (closedRef.current) {
            return;
        }
        const next = draft.trim();
        if (next && next !== displayTitle) {
            aui.threadListItem.rename(next);
        }
        closedRef.current = true;
        setEditing(false);
    };

    const cancelEdit = () => {
        closedRef.current = true;
        setEditing(false);
    };

    return (
        <ThreadListItemPrimitive.Root className="group relative mb-0.5 flex items-center rounded-[6px] text-[var(--fg-muted)] transition-colors duration-150 hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] data-[active=true]:bg-[var(--fill-soft)] data-[active=true]:text-[var(--fg)]">
            {editing ? (
                <div className="min-w-0 flex-1 px-2 py-1.5">
                    <input
                        type="text"
                        value={draft}
                        maxLength={200}
                        autoFocus
                        aria-label={`重命名会话 ${displayTitle}`}
                        title="Enter 保存，Esc 取消"
                        onFocus={event => event.currentTarget.select()}
                        onChange={event => setDraft(event.target.value)}
                        onKeyDown={event => {
                            if (event.key === "Enter") {
                                event.preventDefault();
                                commitEdit();
                            } else if (event.key === "Escape") {
                                event.preventDefault();
                                cancelEdit();
                            }
                        }}
                        onBlur={commitEdit}
                        className="w-full rounded-[4px] border border-[var(--ring)] bg-[var(--bg-surface)] px-1.5 py-0.5 text-[12.5px] leading-[18px] text-[var(--fg)] outline-none"
                    />
                </div>
            ) : (
                <div className="min-w-0 flex-1" onClick={onNavigate}>
                    <ThreadListItemPrimitive.Trigger className="flex min-h-9 w-full items-center gap-2 px-2 py-1.5 text-left">
                        <MessageIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg-faint)]"/>
                        <span className="min-w-0 flex-1">
                            <span className="block truncate text-[12.5px] leading-[18px]">
                                <ThreadListItemPrimitive.Title fallback="新会话"/>
                            </span>
                            <span className="block truncate text-[10px] leading-[14px] text-[var(--fg-faint)]">
                                {formatSessionTime(lastMessageAt)}
                            </span>
                        </span>
                    </ThreadListItemPrimitive.Trigger>
                </div>
            )}
            {!editing && status !== "new" && (
                <button
                    type="button"
                    aria-label="重命名会话"
                    title="重命名会话"
                    onClick={event => {
                        event.stopPropagation();
                        startEdit();
                    }}
                    className="mr-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-[6px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill)] hover:text-[var(--fg)] md:opacity-0 md:group-hover:opacity-100 md:focus:opacity-100"
                >
                    <EditIcon className="h-3.5 w-3.5"/>
                </button>
            )}
            {!editing && status !== "new" && (
                <button
                    type="button"
                    aria-label="删除会话"
                    title="删除会话"
                    onClick={event => {
                        event.stopPropagation();
                        onDeleteRequest({id, title: displayTitle});
                    }}
                    className="mr-1 flex h-9 w-9 shrink-0 items-center justify-center rounded-[6px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill)] hover:text-[var(--danger-fg)] active:scale-95 md:h-7 md:w-7 md:opacity-0 md:group-hover:opacity-100 md:focus:opacity-100"
                >
                    <TrashIcon className="h-3.5 w-3.5"/>
                </button>
            )}
        </ThreadListItemPrimitive.Root>
    );
}

function formatSessionTime(date?: Date): string {
    if (!date || Number.isNaN(date.getTime())) {
        return "最近";
    }
    const now = new Date();
    if (date.toDateString() === now.toDateString()) {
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
