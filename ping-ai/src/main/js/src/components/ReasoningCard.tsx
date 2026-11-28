/**
 * 思维链卡片（2026-11-27 补充）：流式思考时展开 + 动画，完成后折叠为一行摘要，点击展开。
 * 样式克制（Q56）：浅底、左侧竖线、斜体正文；尊重 prefers-reduced-motion。
 */

import {useEffect, useState} from 'react';

type Props = {
    text: string;
    /** 思考进行中（part status=running 或消息 running） */
    running: boolean;
};

export default function ReasoningCard({text, running}: Props) {
    // 流式中默认展开，结束后折叠（保留可展开回顾）
    const [open, setOpen] = useState(running);

    useEffect(() => {
        if (running) setOpen(true);
        else if (text) setOpen(false);
    }, [running, text]);

    if (!text) return null;

    const summary = running
        ? '思考中…'
        : `已思考 · ${text.length} 字`;

    return (
        <div className="reasoning-card overflow-hidden rounded-xl border border-slate-200/80 bg-slate-50/80 shadow-sm">
            <button
                type="button"
                className="flex min-h-8 w-full items-center gap-1.5 px-3 py-2 text-left text-xs text-slate-500 transition hover:text-slate-700 active:bg-slate-100"
                onClick={() => setOpen(v => !v)}
                aria-expanded={open}
            >
                <span className={`inline-block ${running ? 'animate-pulse' : ''}`}>🧠</span>
                <span>{summary}</span>
                <span className="ml-auto text-slate-400">{open ? '收起' : '展开'}</span>
            </button>
            {open && (
                <div className="reasoning-body border-t border-slate-200/80 px-3 py-2 text-xs italic leading-relaxed text-slate-500">
                    {text}
                    {running && <span className="caret ml-0.5 not-italic"/>}
                </div>
            )}
        </div>
    );
}
