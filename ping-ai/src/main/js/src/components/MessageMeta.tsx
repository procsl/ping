/**
 * 气泡下详情入口（观测面板，2026-11-27）：消耗徽标按钮，点开面板展示
 * —— token 消耗明细（总计突出 + 缓存命中带占比进度条）
 * —— 原始请求数据 / 原始响应数据（JsonView 高亮）
 * 无任何观测数据（老消息/本地占位/生成中）时不渲染。
 *
 * <p>移动端优先（Q53）：消耗用单列行式（iOS 设置风格，窄屏最清晰）；
 * 触摸目标 ≥32px；JSON 换行展示不横向滚动。</p>
 */

import {useState} from 'react';
import JsonView from './JsonView';
import type {UsageInfo} from '../transport/aiTransport';

type Props = {
    usage?: UsageInfo;
    response?: unknown;
    requestData?: string;
};

function fmt(n?: number): string {
    return n != null ? n.toLocaleString() : '—';
}

/** 消耗行：label 左、值右（窄屏两端对齐最易扫读） */
function Row({label, value, strong}: {label: string; value: string; strong?: boolean}) {
    return (
        <div className="flex items-center justify-between gap-3 py-1.5">
            <span className="text-slate-500">{label}</span>
            <span className={strong ? 'text-sm font-semibold text-slate-800' : 'text-slate-700'}>
                {value}
            </span>
        </div>
    );
}

export default function MessageMeta({usage, response, requestData}: Props) {
    const [open, setOpen] = useState(false);

    if (!usage && !response && !requestData) return null;

    // 缓存命中占比 = cached / prompt（供应商常给 null，无值不画条）
    const prompt = usage?.prompt_tokens;
    const cached = usage?.cached_tokens;
    const cachePct = prompt && prompt > 0 && cached != null
        ? Math.min(100, (cached / prompt) * 100)
        : null;

    const label = usage?.total_tokens != null ? `${usage.total_tokens.toLocaleString()} tokens` : '详情';

    return (
        <div className="px-3 pb-1.5 pt-0.5">
            <button
                type="button"
                aria-expanded={open}
                className="inline-flex min-h-8 items-center gap-1.5 rounded-full border border-slate-200 bg-white px-3 py-1 text-xs text-slate-500 shadow-sm transition hover:border-indigo-300 hover:text-indigo-600 active:scale-95"
                onClick={() => setOpen(v => !v)}
            >
                ▤ {label}
                <span className="text-[10px]">{open ? '▲' : '▼'}</span>
            </button>

            {open && (
                <div className="meta-panel mt-1.5 overflow-hidden rounded-xl border border-slate-200 bg-white shadow-sm">
                    {usage && (
                        <div className="px-3 pt-2.5">
                            <div className="mb-0.5 text-xs font-medium text-slate-400">消耗</div>
                            <div className="divide-y divide-slate-100">
                                <Row label="总计" value={`${fmt(usage.total_tokens)} tokens`} strong/>
                                <Row label="输入" value={fmt(usage.prompt_tokens)}/>
                                <Row label="输出" value={fmt(usage.completion_tokens)}/>
                                <div className="py-1.5">
                                    <div className="flex items-center justify-between gap-3">
                                        <span className="text-slate-500">缓存命中</span>
                                        <span className="text-slate-700">
                                            {fmt(cached)}
                                            {cachePct != null && (
                                                <span className="text-slate-400">（{cachePct.toFixed(1)}%）</span>
                                            )}
                                        </span>
                                    </div>
                                    {cachePct != null && (
                                        <div className="mt-1.5 h-1.5 overflow-hidden rounded-full bg-slate-100">
                                            <div
                                                className="h-full rounded-full bg-emerald-400 transition-[width] duration-500"
                                                style={{width: `${cachePct}%`}}
                                            />
                                        </div>
                                    )}
                                </div>
                                <Row label="推理" value={fmt(usage.reasoning_tokens)}/>
                            </div>
                        </div>
                    )}
                    {requestData && (
                        <div className="px-3 pb-3">
                            <JsonView label="原始请求数据" data={requestData}/>
                        </div>
                    )}
                    {response !== undefined && response !== null && (
                        <div className="px-3 pb-3">
                            <JsonView label="原始响应数据" data={response}/>
                        </div>
                    )}
                </div>
            )}
        </div>
    );
}
