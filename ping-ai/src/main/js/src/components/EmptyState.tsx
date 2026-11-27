/**
 * 空态（Q52）：居中引导语 + 可点击建议（直接发送）。
 */

type Props = {
    /** 无会话时展示更强引导 */
    hasSession: boolean;
    /** 点击建议直接发送 */
    onPick?: (text: string) => void;
};

const SUGGESTIONS = [
    '介绍一下你自己',
    '帮我写一段周报',
    '杭州有什么好玩的？',
];

export default function EmptyState({hasSession, onPick}: Props) {
    return (
        <div className="flex h-full flex-col items-center justify-center px-6 text-center">
            <div className="mb-4 flex h-16 w-16 items-center justify-center rounded-2xl bg-indigo-50 text-3xl">
                💬
            </div>
            <div className="mb-1.5 text-base font-semibold text-slate-700">
                {hasSession ? '开始对话吧' : '选择或新建一个会话'}
            </div>
            <div className="mb-5 text-sm text-slate-400">
                {hasSession
                    ? '输入问题回车发送；支持图片、语音与工具调用'
                    : '点击左上角 ☰ 管理会话，或直接在下方输入'}
            </div>
            {hasSession && onPick && (
                <div className="flex flex-col gap-2.5">
                    {SUGGESTIONS.map(s => (
                        <button
                            key={s}
                            type="button"
                            className="rounded-full border border-slate-200 bg-white px-5 py-2.5 text-sm text-slate-600 shadow-sm transition hover:border-indigo-300 hover:text-indigo-600 active:scale-95"
                            onClick={() => onPick(s)}
                        >
                            {s}
                        </button>
                    ))}
                </div>
            )}
        </div>
    );
}
