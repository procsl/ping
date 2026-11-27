/**
 * JSON 高亮视图（观测面板，2026-11-27）。
 * 手写 tokenizer → React 元素渲染（天然 HTML 转义，无 XSS 面；零第三方依赖）。
 * 支持对象与 JSON 字符串输入（自动美化）、限高滚动、一键复制。
 */

import {useMemo, useState} from 'react';

type Seg = {text: string; cls: string};

/** JSON 语法着色（key 紫 / string 绿 / number 橙 / 字面量红 / 结构符灰） */
const TOKEN_RE =
    /("(?:\\.|[^"\\])*")(\s*:)?|(-?\d+(?:\.\d+)?(?:[eE][+-]?\d+)?)|\b(true|false|null)\b|([{}[\],:])/g;

function tokenize(json: string): Seg[] {
    const segs: Seg[] = [];
    let last = 0;
    let m: RegExpExecArray | null;
    TOKEN_RE.lastIndex = 0;
    while ((m = TOKEN_RE.exec(json)) !== null) {
        if (m.index > last) segs.push({text: json.slice(last, m.index), cls: ''});
        if (m[1] !== undefined) {
            if (m[2] !== undefined) {
                segs.push({text: m[1], cls: 'text-indigo-600'});   // key
                segs.push({text: m[2], cls: 'text-slate-400'});    // 冒号
            } else {
                segs.push({text: m[1], cls: 'text-emerald-600'});  // string
            }
        } else if (m[3] !== undefined) {
            segs.push({text: m[3], cls: 'text-amber-600'});        // number
        } else if (m[4] !== undefined) {
            segs.push({text: m[4], cls: 'text-rose-500'});         // true/false/null
        } else if (m[5] !== undefined) {
            segs.push({text: m[5], cls: 'text-slate-400'});        // 结构符
        }
        last = TOKEN_RE.lastIndex;
    }
    if (last < json.length) segs.push({text: json.slice(last), cls: ''});
    return segs;
}

/** 对象/字符串 → 美化 JSON 文本（字符串尝试 parse，失败按原文展示） */
function prettify(data: unknown): string {
    if (typeof data === 'string') {
        try {
            return JSON.stringify(JSON.parse(data), null, 2);
        } catch {
            return data;
        }
    }
    try {
        return JSON.stringify(data, null, 2) ?? String(data);
    } catch {
        return String(data);
    }
}

type Props = {
    /** 数据：对象或 JSON 字符串 */
    data: unknown;
    /** 节标题 */
    label: string;
};

export default function JsonView({data, label}: Props) {
    const [copied, setCopied] = useState(false);
    const text = useMemo(() => prettify(data), [data]);
    const segs = useMemo(() => tokenize(text), [text]);

    const copy = () => {
        void navigator.clipboard.writeText(text).then(() => {
            setCopied(true);
            window.setTimeout(() => setCopied(false), 1200);
        }).catch(() => { /* 剪贴板不可用时静默 */ });
    };

    return (
        <div className="mt-2.5">
            <div className="mb-1 flex items-center justify-between">
                <span className="text-xs font-medium text-slate-500">{label}</span>
                <button
                    type="button"
                    className="rounded px-1.5 py-0.5 text-xs text-slate-400 transition hover:bg-slate-100 hover:text-slate-600"
                    onClick={copy}
                >
                    {copied ? '已复制' : '复制'}
                </button>
            </div>
            <pre className="max-h-56 overflow-y-auto whitespace-pre-wrap break-words rounded-lg bg-slate-50 p-2.5 font-mono text-xs leading-5 text-slate-700">
                {segs.map((s, i) => (
                    <span key={i} className={s.cls}>{s.text}</span>
                ))}
            </pre>
        </div>
    );
}
