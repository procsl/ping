/**
 * 工具调用卡片（Q52）：工具名 + 状态（转圈/✓/✗），默认折叠、点击展开 args 与 result。
 */

import {useState} from 'react';
import type {ToolRun} from '../transport/aiTransport';

type Props = {
    tool: ToolRun;
};

export default function ToolCallCard({tool}: Props) {
    const [expanded, setExpanded] = useState(false);

    const icon = tool.status === 'running'
        ? <span className="inline-block animate-spin text-indigo-500">⟳</span>
        : tool.status === 'done'
            ? <span className="text-green-600">✓</span>
            : <span className="text-red-600">✗</span>;

    return (
        <div className="overflow-hidden rounded-xl border border-slate-200 bg-slate-50/80 text-sm shadow-sm">
            <button
                type="button"
                className="flex min-h-8 w-full items-center gap-2 px-3 py-2 text-left transition active:bg-slate-100"
                onClick={() => setExpanded(v => !v)}
                aria-expanded={expanded}
            >
                {icon}
                <span className="font-medium text-slate-700">{tool.toolName}</span>
                <span className="ml-auto text-xs text-slate-400">
                    {expanded ? '收起' : '详情'}
                </span>
            </button>
            {expanded && (
                <div className="border-t border-slate-200 px-3 py-2 text-xs">
                    <div className="mb-1 font-medium text-slate-500">参数</div>
                    <pre className="mb-2 overflow-x-auto whitespace-pre-wrap break-all text-slate-700">
                        {formatJson(tool.argsText)}
                    </pre>
                    <div className="mb-1 font-medium text-slate-500">结果</div>
                    <pre className="overflow-x-auto whitespace-pre-wrap break-all text-slate-700">
                        {tool.status === 'running' ? '执行中…' : (tool.result ?? '')}
                    </pre>
                </div>
            )}
        </div>
    );
}

/** args 是 JSON 字符串，尽量格式化展示 */
function formatJson(text: string): string {
    try {
        return JSON.stringify(JSON.parse(text), null, 2);
    } catch {
        return text || '{}';
    }
}
