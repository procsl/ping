/**
 * 设置弹窗（2026-11-27 config REST）：模型下拉（供应商模型列表）+ 默认系统提示词。
 * 打开时 GET /v1/ai/config，保存 PUT；模型下轮对话生效，提示词下次取历史即生效。
 */

import {useCallback, useEffect, useState} from 'react';

type ModelItem = {
    id: string;
    name: string;
};

type ConfigView = {
    model: string;
    system_prompt: string;
    models: ModelItem[];
};

type Props = {
    open: boolean;
    onClose: () => void;
};

export default function SettingsDialog({open, onClose}: Props) {
    const [loading, setLoading] = useState(false);
    const [saving, setSaving] = useState(false);
    const [error, setError] = useState<string | null>(null);
    const [model, setModel] = useState('');
    const [systemPrompt, setSystemPrompt] = useState('');
    const [models, setModels] = useState<ModelItem[]>([]);

    // 打开时拉配置
    useEffect(() => {
        if (!open) return;
        setLoading(true);
        setError(null);
        fetch('/v1/ai/config')
            .then(resp => {
                if (!resp.ok) throw new Error(`配置加载失败（${resp.status}）`);
                return resp.json() as Promise<ConfigView>;
            })
            .then(cfg => {
                setModel(cfg.model ?? '');
                setSystemPrompt(cfg.system_prompt ?? '');
                setModels(cfg.models ?? []);
            })
            .catch(e => setError(e instanceof Error ? e.message : '配置加载失败'))
            .finally(() => setLoading(false));
    }, [open]);

    const save = useCallback(async () => {
        setSaving(true);
        setError(null);
        try {
            const resp = await fetch('/v1/ai/config', {
                method: 'PUT',
                headers: {'Content-Type': 'application/json'},
                body: JSON.stringify({model, system_prompt: systemPrompt}),
            });
            if (!resp.ok) {
                const detail = await resp.text().catch(() => '');
                throw new Error(detail || `保存失败（${resp.status}）`);
            }
            const cfg = await resp.json() as ConfigView;
            setModel(cfg.model ?? '');
            setSystemPrompt(cfg.system_prompt ?? '');
            setModels(cfg.models ?? []);
            onClose();
        } catch (e) {
            setError(e instanceof Error ? e.message : '保存失败');
        } finally {
            setSaving(false);
        }
    }, [model, systemPrompt, onClose]);

    if (!open) return null;

    return (
        <div className="fixed inset-0 z-50 flex items-end justify-center md:items-center" role="presentation">
            {/* 遮罩 */}
            <div
                className="absolute inset-0 bg-black/40"
                role="presentation"
                onClick={onClose}
            />
            {/* 面板：移动端底部滑入、限高可滚（小屏防溢出，Q53 移动优先）；桌面居中卡片 */}
            <div
                className="relative flex max-h-[85dvh] w-full max-w-lg flex-col rounded-t-2xl bg-white p-5 shadow-2xl md:rounded-2xl"
                role="dialog"
                aria-modal="true"
                aria-label="设置"
            >
                <div className="mb-4 flex items-center justify-between">
                    <span className="text-base font-semibold text-slate-800">设置</span>
                    <button
                        type="button"
                        aria-label="关闭设置"
                        className="flex h-10 w-10 items-center justify-center rounded-lg text-lg text-slate-400 transition hover:bg-slate-100 hover:text-slate-600"
                        onClick={onClose}
                    >
                        ×
                    </button>
                </div>

                {loading ? (
                    <div className="py-8 text-center text-sm text-slate-400">加载中…</div>
                ) : (
                    <div className="flex min-h-0 flex-col gap-4 overflow-y-auto">
                        {/* 模型 */}
                        <label className="flex flex-col gap-1.5">
                            <span className="text-sm font-medium text-slate-600">模型</span>
                            <select
                                value={model}
                                onChange={e => setModel(e.target.value)}
                                className="rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm text-slate-800 outline-none transition focus:border-indigo-300 focus:ring-2 focus:ring-indigo-100"
                            >
                                {/* 当前模型不在供应商列表时补一项，避免 select 无法回显 */}
                                {model && !models.some(m => m.id === model) && (
                                    <option value={model}>{model}</option>
                                )}
                                {models.map(m => (
                                    <option key={m.id} value={m.id}>{m.name}</option>
                                ))}
                                {models.length === 0 && (
                                    <option value={model}>{model || '（模型列表暂不可用）'}</option>
                                )}
                            </select>
                            <span className="text-xs text-slate-400">
                                列表来自模型供应商，下一轮对话生效
                            </span>
                        </label>

                        {/* 默认系统提示词 */}
                        <label className="flex flex-col gap-1.5">
                            <span className="text-sm font-medium text-slate-600">默认系统提示词</span>
                            <textarea
                                value={systemPrompt}
                                onChange={e => setSystemPrompt(e.target.value)}
                                rows={5}
                                maxLength={20000}
                                placeholder="例如：你是一个乐于助人的 AI 助手…"
                                className="resize-none rounded-xl border border-slate-200 bg-white px-3 py-2.5 text-sm leading-6 text-slate-800 outline-none transition focus:border-indigo-300 focus:ring-2 focus:ring-indigo-100"
                            />
                            <span className="text-xs text-slate-400">
                                {systemPrompt.length}/20000 · 新会话与下次对话生效
                            </span>
                        </label>

                        {error && (
                            <div className="rounded-lg bg-red-50 px-3 py-2 text-sm text-red-600">
                                {error}
                            </div>
                        )}

                        <div className="flex justify-end gap-2.5">
                            <button
                                type="button"
                                className="rounded-xl border border-slate-200 px-4 py-2 text-sm text-slate-600 transition hover:bg-slate-50 active:scale-95"
                                onClick={onClose}
                            >
                                取消
                            </button>
                            <button
                                type="button"
                                disabled={saving}
                                className="rounded-xl bg-indigo-600 px-5 py-2 text-sm font-medium text-white shadow-sm transition hover:bg-indigo-700 active:scale-95 disabled:cursor-not-allowed disabled:opacity-50"
                                onClick={() => void save()}
                            >
                                {saving ? '保存中…' : '保存'}
                            </button>
                        </div>
                    </div>
                )}
            </div>
        </div>
    );
}
