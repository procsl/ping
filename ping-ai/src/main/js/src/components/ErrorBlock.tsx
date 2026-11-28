/**
 * 错误块（Q55）：WS error 在消息流内渲染（红框 + 文案 + code），不出 toast。
 * CONTEXT_OVERFLOW 文案固定 + 新建会话按钮（Q55/Q37）。
 */

import type {AiError} from '../transport/aiTransport';

type Props = {
    error: AiError;
    /** CONTEXT_OVERFLOW 时「新建会话」动作 */
    onNewSession?: () => void;
};

export default function ErrorBlock({error, onNewSession}: Props) {
    const isOverflow = error.code === 'CONTEXT_OVERFLOW';
    const isStream = error.code === 'STREAM_INTERRUPTED';
    return (
        <div
            className={`message-column my-3 rounded-lg border px-4 py-3 text-sm ${
                isStream ? 'border-amber-300 bg-amber-50 text-amber-800' : 'border-red-300 bg-red-50 text-red-700'
            }`}
            role="alert"
        >
            <div className="flex items-start gap-2">
                <span className="mt-0.5 font-bold">{isStream ? '⚠' : '✕'}</span>
                <div className="flex-1">
                    <div>
                        {isOverflow ? '上下文已超出模型上限，请新建会话' : error.message}
                    </div>
                    <div className="mt-1 text-xs opacity-60">
                        错误码：{error.code}{isStream ? ' · 上方已生成内容可继续查看，建议缩短问题后重试' : ''}
                    </div>
                </div>
                {isOverflow && onNewSession && (
                    <button
                        type="button"
                        className="shrink-0 rounded-md bg-red-600 px-3 py-1.5 text-xs font-medium text-white hover:bg-red-700"
                        onClick={onNewSession}
                    >
                        新建会话
                    </button>
                )}
            </div>
        </div>
    );
}
