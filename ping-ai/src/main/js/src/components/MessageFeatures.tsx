/**
 * 消息功能栏（2026-11-29）：每条助手消息下方的一排功能按钮区——
 * 将来可扩展更多功能，当前只有一个「调试信息」按钮（代码图标 </>）；
 * 点击后居中弹出请求信息面板（modal），点外部/Esc/关闭按钮收起，
 * 面板不改变消息流的 DOM 布局（不影响聊天面板与滚动位置）。
 */

import { useEffect, useState } from "react";
import JsonView from "./JsonView";
import type { UsageInfo } from "../transport/aiTransport";

type Props = {
  usage?: UsageInfo;
  response?: unknown;
  requestData?: string;
  showSource?: boolean;
  onToggleSource?: () => void;
};

function fmt(n?: number): string {
  return n != null ? n.toLocaleString() : "—";
}

function Row({
  label,
  value,
  strong,
}: {
  label: string;
  value: string;
  strong?: boolean;
}) {
  return (
    <div className="flex items-center justify-between gap-3 py-1">
      <span className="text-[#6f6c6c]">{label}</span>
      <span
        className={strong ? "font-semibold text-[#201d1d]" : "text-[#3a3737]"}
      >
        {value}
      </span>
    </div>
  );
}

export default function MessageFeatures({
  usage,
  response,
  requestData,
  showSource,
  onToggleSource,
}: Props) {
  const [show, setShow] = useState(false);

  // Esc 收起（点外部由遮罩层处理）；面板打开时锁定 body 滚动，关闭后恢复
  useEffect(() => {
    if (!show) return;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setShow(false);
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [show]);

  const hasDebug = !!(usage || response || requestData);
  if (!hasDebug && !onToggleSource) return null;

  const prompt = usage?.prompt_tokens;
  const cached = usage?.cached_tokens;
  const cachePct =
    prompt && prompt > 0 && cached != null
      ? Math.min(100, (cached / prompt) * 100)
      : null;

  return (
    <>
      {/* 功能按钮栏（当前：调试信息；将来在此追加更多按钮） */}
      <div className="mt-1 flex flex-wrap items-center gap-1.5">
        <button
          type="button"
          aria-label="调试信息"
          title="查看本次请求/响应信息"
          className="inline-flex h-7 items-center gap-1.5 rounded-md border border-[#e5e2e0] bg-[#f8f7f7] px-2 text-[#6f6c6c] transition hover:border-[#007aff]/50 hover:text-[#007aff]"
          onClick={() => setShow(true)}
        >
          <span
            aria-hidden="true"
            className="font-mono text-xs tracking-tighter"
          >
            &lt;/&gt;
          </span>
        </button>
        {onToggleSource && (
          <button
            type="button"
            aria-label={showSource ? "显示渲染效果" : "显示 Markdown 源码"}
            title={showSource ? "显示渲染效果" : "显示 Markdown 源码"}
            className="inline-flex h-7 items-center rounded-md border border-[#e5e2e0] bg-[#f8f7f7] px-2 font-mono text-xs text-[#6f6c6c] transition hover:border-[#007aff]/50 hover:text-[#007aff]"
            onClick={onToggleSource}
          >
            {showSource ? "渲染" : "源码"}
          </button>
        )}
      </div>

      {/* 居中弹层：fixed 覆盖层，不进入消息流——不改变聊天面板布局/滚动 */}
      {show && (
        <div className="fixed inset-0 z-50 flex items-center justify-center p-4">
          <div
            className="absolute inset-0 bg-black/30"
            onClick={() => setShow(false)}
            role="presentation"
          />
          <div
            className="relative flex max-h-[70vh] w-full max-w-2xl flex-col overflow-hidden rounded-xl border border-[#e5e2e0] bg-[#fdfcfc] shadow-lg"
            role="dialog"
            aria-modal="true"
            aria-label="本次请求信息"
          >
            <div className="flex shrink-0 items-center justify-between border-b border-[#e5e2e0] px-4 py-3">
              <span className="text-sm font-semibold text-[#201d1d]">
                本次请求信息
              </span>
              <button
                type="button"
                aria-label="关闭"
                className="flex h-8 w-8 items-center justify-center text-lg text-[#9a9898] hover:text-[#201d1d]"
                onClick={() => setShow(false)}
              >
                ×
              </button>
            </div>
            <div className="min-h-0 flex-1 overflow-y-auto px-4 py-3 text-sm">
              {usage && (
                <div className="mb-4">
                  <div className="mb-1 text-xs font-medium text-[#9a9898]">
                    消耗
                  </div>
                  <div className="divide-y divide-[#e5e2e0]">
                    <Row
                      label="总计"
                      value={`${fmt(usage.total_tokens)} tokens`}
                      strong
                    />
                    <Row label="输入" value={fmt(usage.prompt_tokens)} />
                    <Row label="输出" value={fmt(usage.completion_tokens)} />
                    <div className="py-1">
                      <div className="flex items-center justify-between gap-3">
                        <span className="text-[#6f6c6c]">缓存命中</span>
                        <span className="text-[#3a3737]">
                          {fmt(cached)}
                          {cachePct != null && (
                            <span className="text-[#9a9898]">
                              （{cachePct.toFixed(1)}%）
                            </span>
                          )}
                        </span>
                      </div>
                      {cachePct != null && (
                        <div className="mt-1.5 h-1.5 overflow-hidden rounded-full bg-[#f0efef]">
                          <div
                            className="h-full rounded-full bg-[#248a3d]"
                            style={{ width: `${cachePct}%` }}
                          />
                        </div>
                      )}
                    </div>
                    <Row label="推理" value={fmt(usage.reasoning_tokens)} />
                  </div>
                </div>
              )}
              {requestData && (
                <JsonView label="原始请求数据" data={requestData} />
              )}
              {response !== undefined && response !== null && (
                <JsonView label="原始响应数据" data={response} />
              )}
              {!usage && !requestData && response == null && (
                <div className="text-[#9a9898]">本次请求暂无详细信息</div>
              )}
            </div>
          </div>
        </div>
      )}
    </>
  );
}
