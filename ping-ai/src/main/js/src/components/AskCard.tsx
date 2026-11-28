/**
 * 模型提问卡片（ask 帧，2026-11-27 状态机）：消息流内渲染，
 * 未答态：问题 + 输入框（发送/跳过）；已答态：✓ 回答文本（模型继续生成时保留）。
 * 数据在 transport 内存（Q44），答完后模型经 Answer 事件继续。
 */

import {useState} from 'react';
import type {PendingAsk} from '../transport/aiTransport';

type Props = {
    ask: PendingAsk;
    onAnswer: (text: string) => void;
};

export default function AskCard({ask, onAnswer}: Props) {
    const [text, setText] = useState('');

    if (ask.answered != null) {
        return (
            <div className="my-2 overflow-hidden rounded-xl border border-emerald-200 bg-emerald-50/70 shadow-sm">
                <div className="flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-emerald-600">
                    ✓ 已回答
                </div>
                <div className="whitespace-pre-wrap break-words px-3 pb-2.5 text-sm text-slate-700">
                    {ask.answered}
                </div>
            </div>
        );
    }

    const submit = () => onAnswer(text);
    const skip = () => onAnswer('');

    return (
        <div className="my-2 overflow-hidden rounded-xl border border-indigo-200 bg-indigo-50/60 shadow-sm">
            <div className="flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-indigo-500">
                ❓ 模型向你提问
            </div>
            <div className="whitespace-pre-wrap break-words px-3 pb-2 text-sm text-slate-700">
                {ask.question}
            </div>
            <div className="flex items-end gap-2 px-3 pb-3">
                <textarea
                    value={text}
                    onChange={e => setText(e.target.value)}
                    onKeyDown={e => {
                        if (e.key === 'Enter' && !e.shiftKey) {
                            e.preventDefault();
                            submit();
                        }
                    }}
                    rows={2}
                    placeholder="输入回答，回车发送…"
                    className="min-h-9 flex-1 resize-none rounded-lg border border-slate-200 bg-white px-2.5 py-1.5 text-sm leading-5 text-slate-800 outline-none transition focus:border-indigo-300 focus:ring-2 focus:ring-indigo-100"
                />
                <button
                    type="button"
                    className="min-h-9 shrink-0 rounded-lg bg-indigo-600 px-3 py-1.5 text-sm font-medium text-white shadow-sm transition hover:bg-indigo-700 active:scale-95"
                    onClick={submit}
                >
                    回答
                </button>
                <button
                    type="button"
                    className="min-h-9 shrink-0 rounded-lg border border-slate-200 bg-white px-3 py-1.5 text-sm text-slate-500 transition hover:bg-slate-50 active:scale-95"
                    onClick={skip}
                >
                    跳过
                </button>
            </div>
        </div>
    );
}
