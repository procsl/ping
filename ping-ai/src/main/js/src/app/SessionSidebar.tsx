import { memo, useState } from "react";
import type { SessionView } from "../sdk";
import {
    CloseIcon,
    MessageIcon,
    PlusIcon,
    SearchIcon,
    SparklesIcon,
    TrashIcon,
} from "./icons";

type Props = {
    sessions: SessionView[];
    currentId: string | null;
    open: boolean;
    onClose: () => void;
    onSelect: (id: string) => void;
    onCreate: () => void;
    onDelete: (id: string) => void;
};

function SessionSidebar({
    sessions,
    currentId,
    open,
    onClose,
    onSelect,
    onCreate,
    onDelete,
}: Props) {
    const [query, setQuery] = useState("");
    const keyword = query.trim().toLowerCase();
    const visible = keyword
        ? sessions.filter(session =>
            (session.title || "新会话").toLowerCase().includes(keyword))
        : sessions;

    const content = (
        <>
            <div className="flex items-center gap-3 px-4 pb-3 pt-4">
                <div className="relative flex h-9 w-9 shrink-0 items-center justify-center rounded-xl bg-zinc-900 text-white shadow-sm">
                    <SparklesIcon className="h-4 w-4"/>
                    <span className="absolute -bottom-0.5 -right-0.5 h-2.5 w-2.5 rounded-full border-2 border-[#fbfbf9] bg-emerald-500"/>
                </div>
                <div className="min-w-0 flex-1">
                    <div className="text-sm font-semibold tracking-tight text-stone-900">
                        Ping Agent
                    </div>
                    <div className="truncate text-[11px] text-stone-400">
                        WorkBuddy 混元工作台
                    </div>
                </div>
                <button
                    type="button"
                    aria-label="关闭会话列表"
                    onClick={onClose}
                    className="flex h-8 w-8 items-center justify-center rounded-lg text-stone-400 transition hover:bg-stone-100 hover:text-stone-700 md:hidden"
                >
                    <CloseIcon className="h-4 w-4"/>
                </button>
            </div>

            <button
                type="button"
                onClick={onCreate}
                className="mx-4 flex h-11 shrink-0 items-center justify-center gap-2 rounded-xl bg-zinc-900 px-4 text-sm font-medium text-white shadow-[0_2px_8px_rgba(28,25,23,0.16)] transition hover:bg-zinc-800 active:scale-[0.99]"
            >
                <PlusIcon className="h-4 w-4"/>
                新建会话
            </button>

            <div className="mx-4 mt-3 flex h-9 shrink-0 items-center gap-2 rounded-xl border border-stone-200/90 bg-white/90 px-3 text-stone-400 transition focus-within:border-stone-400">
                <SearchIcon className="h-3.5 w-3.5 shrink-0"/>
                <input
                    value={query}
                    onChange={event => setQuery(event.target.value)}
                    placeholder="搜索会话"
                    className="min-w-0 flex-1 bg-transparent text-xs text-stone-700 outline-none placeholder:text-stone-400"
                />
                {query && (
                    <button
                        type="button"
                        aria-label="清空搜索"
                        onClick={() => setQuery("")}
                        className="flex h-5 w-5 items-center justify-center rounded-md text-stone-400 hover:bg-stone-100 hover:text-stone-600"
                    >
                        <CloseIcon className="h-3 w-3"/>
                    </button>
                )}
            </div>

            <div className="px-4 pb-1 pt-4 text-[10px] font-medium uppercase tracking-[0.16em] text-stone-400">
                最近会话 {sessions.length > 0 && <span className="ml-0.5 text-stone-300">{sessions.length}</span>}
            </div>

            <div className="scrollbar-thin min-h-0 flex-1 overflow-y-auto px-2 pb-2">
                {visible.map(session => (
                    <SessionItem
                        key={session.id}
                        session={session}
                        active={session.id === currentId}
                        onSelect={() => onSelect(session.id)}
                        onDelete={() => onDelete(session.id)}
                    />
                ))}

                {sessions.length > 0 && visible.length === 0 && (
                    <div className="px-3 py-10 text-center text-xs text-stone-400">
                        没有匹配的会话
                    </div>
                )}

                {sessions.length === 0 && (
                    <div className="flex flex-col items-center px-3 py-10 text-center">
                        <span className="flex h-10 w-10 items-center justify-center rounded-xl bg-stone-100 text-stone-400">
                            <MessageIcon className="h-4 w-4"/>
                        </span>
                        <span className="mt-3 text-xs text-stone-500">还没有会话</span>
                        <span className="mt-1 text-[11px] text-stone-400">
                            点击上方按钮开始第一次对话
                        </span>
                    </div>
                )}
            </div>

            <div className="mt-auto border-t border-stone-200/80 p-4">
                <div className="flex items-center gap-2.5 rounded-xl bg-white/80 px-3 py-2.5 ring-1 ring-stone-200/70">
                    <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-emerald-50 text-emerald-700 ring-1 ring-emerald-100">
                        <SparklesIcon className="h-3.5 w-3.5"/>
                    </span>
                    <div className="min-w-0">
                        <div className="truncate text-[11px] font-medium text-stone-700">
                            WorkBuddy 混元
                        </div>
                        <div className="truncate text-[10px] text-stone-400">
                            流式输出 · 工具审批
                        </div>
                    </div>
                    <span className="ml-auto h-1.5 w-1.5 shrink-0 rounded-full bg-emerald-500"/>
                </div>
            </div>
        </>
    );

    return (
        <>
            <aside className="hidden w-[276px] shrink-0 flex-col border-r border-stone-200/80 bg-[#fbfbf9] md:flex">
                {content}
            </aside>

            {open && (
                <div className="fixed inset-0 z-40 md:hidden">
                    <button
                        type="button"
                        aria-label="关闭会话列表"
                        className="absolute inset-0 bg-stone-900/25 backdrop-blur-sm"
                        onClick={onClose}
                    />
                    <aside className="animate-drawer-in absolute inset-y-0 left-0 flex w-[84vw] max-w-[300px] flex-col bg-[#fbfbf9] shadow-2xl">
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
        <div className={`group relative mb-1 flex items-center rounded-xl transition ${
            active
                ? "bg-white shadow-[0_1px_2px_rgba(28,25,23,0.05)] ring-1 ring-stone-200/90"
                : "hover:bg-white/70"
        }`}>
            {active && (
                <span className="absolute left-0 top-1/2 h-5 w-0.5 -translate-y-1/2 rounded-full bg-emerald-500"/>
            )}
            <button
                type="button"
                onClick={onSelect}
                className="flex min-h-12 min-w-0 flex-1 items-center gap-2.5 px-2.5 py-2 text-left"
            >
                <span className={`flex h-7 w-7 shrink-0 items-center justify-center rounded-lg transition ${
                    active
                        ? "bg-zinc-900 text-white"
                        : "bg-stone-100 text-stone-500 group-hover:bg-white"
                }`}>
                    <MessageIcon className="h-3.5 w-3.5"/>
                </span>
                <span className="min-w-0 flex-1">
                    <span className={`block truncate text-[13px] ${
                        active ? "font-medium text-stone-900" : "text-stone-600"
                    }`}>
                        {title}
                    </span>
                    <span className="mt-0.5 block truncate text-[10px] text-stone-400">
                        {formatSessionTime(session.createdAt)}
                    </span>
                </span>
            </button>
            <button
                type="button"
                aria-label="删除会话"
                onClick={onDelete}
                className="mr-1.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-stone-400 transition hover:bg-red-50 hover:text-red-500 md:opacity-0 md:group-hover:opacity-100 md:focus:opacity-100"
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
