export type SessionView = {
    id: string;
    title: string;
    created_at: string;
    expires_at: string;
};

type Props = {
    sessions: SessionView[];
    currentId: string | null;
    open: boolean;
    onClose: () => void;
    onSelect: (id: string) => void;
    onCreate: () => void;
    onDelete: (id: string) => void;
};

export default function SessionSidebar({
    sessions,
    currentId,
    open,
    onClose,
    onSelect,
    onCreate,
    onDelete,
}: Props) {
    const content = (
        <>
            <div className="flex h-14 shrink-0 items-center justify-between border-b border-zinc-200 px-4">
                <div className="text-sm font-medium text-zinc-500">
                    会话 <span className="text-zinc-400">{sessions.length}</span>
                </div>
                <button
                    type="button"
                    onClick={onCreate}
                    className="flex h-9 items-center rounded-lg bg-zinc-900 px-3 text-sm font-medium text-white active:bg-zinc-700"
                >
                    + 新会话
                </button>
            </div>

            <div className="min-h-0 flex-1 overflow-y-auto p-2">
                {sessions.map(session => (
                    <SessionItem
                        key={session.id}
                        session={session}
                        active={session.id === currentId}
                        onSelect={() => onSelect(session.id)}
                        onDelete={() => onDelete(session.id)}
                    />
                ))}

                {sessions.length === 0 && (
                    <div className="px-3 py-10 text-center text-sm text-zinc-400">
                        还没有会话
                    </div>
                )}
            </div>
        </>
    );

    return (
        <>
            <aside className="hidden w-72 shrink-0 flex-col border-r border-zinc-200 bg-white md:flex">
                {content}
            </aside>

            {open && (
                <div className="fixed inset-0 z-40 md:hidden">
                    <button
                        type="button"
                        aria-label="关闭会话列表"
                        className="absolute inset-0 bg-black/30"
                        onClick={onClose}
                    />
                    <aside className="absolute inset-y-0 left-0 flex w-[82vw] max-w-80 flex-col bg-white shadow-2xl">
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
    return (
        <div
            className={`group mb-1 flex items-center gap-1 rounded-lg px-1 ${
                active ? "bg-zinc-100" : "hover:bg-zinc-50"
            }`}
        >
            <button
                type="button"
                onClick={onSelect}
                className={`min-h-11 min-w-0 flex-1 truncate rounded-lg px-3 text-left text-sm ${
                    active ? "font-medium text-zinc-900" : "text-zinc-700"
                }`}
            >
                {session.title || "新会话"}
            </button>
            <button
                type="button"
                aria-label="删除会话"
                onClick={onDelete}
                className="flex h-11 w-9 shrink-0 items-center justify-center text-lg text-zinc-400 active:text-red-600"
            >
                ×
            </button>
        </div>
    );
}
