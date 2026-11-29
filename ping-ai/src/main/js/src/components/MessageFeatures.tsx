/**
 * 消息功能列表（2026-11-29）：轻量行内功能入口（将来可扩展更多功能），
 * 当前只有一个「请求/响应」按钮——点击浮出面板（popover，锚定按钮），
 * 展示本次请求的消耗明细与原始请求/响应 JSON。
 *
 * 浮出式：absolute 定位在按钮附近，不用全屏遮罩、不遮挡底部输入区；
 * 点击外部或 Esc 关闭。
 */

import { useEffect, useRef, useState } from "react";
import JsonView from "./JsonView";
import type { UsageInfo } from "../transport/aiTransport";

type Props = {
  usage?: UsageInfo;
  response?: unknown;
  requestData?: string;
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
}: Props) {
  const [show, setShow] = useState(false);
  const wrapRef = useRef<HTMLDivElement>(null);

  // 点击外部 / Esc 关闭浮层
  useEffect(() => {
    if (!show) return;
    const onDown = (e: MouseEvent) => {
      if (!wrapRef.current?.contains(e.target as Node)) setShow(false);
    };
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setShow(false);
    };
    document.addEventListener("mousedown", onDown);
    document.addEventListener("keydown", onKey);
    return () => {
      document.removeEventListener("mousedown", onDown);
      document.removeEventListener("keydown", onKey);
    };
  }, [show]);

  if (!usage && !response && !requestData) return null;

  const prompt = usage?.prompt_tokens;
  const cached = usage?.cached_tokens;
  const cachePct =
    prompt && prompt > 0 && cached != null
      ? Math.min(100, (cached / prompt) * 100)
      : null;
  const shortTokens =
    usage?.total_tokens != null
      ? usage.total_tokens >= 1000
        ? `${(usage.total_tokens / 1000).toFixed(1)}k`
        : String(usage.total_tokens)
      : null;

  return (
    <div ref={wrapRef} className="relative mt-1 inline-block text-xs">
      {/* 轻量功能入口：图标 + 名称 + 用量（单行、极小占用） */}
      <button
        type="button"
        aria-expanded={show}
        className="inline-flex min-h-6 items-center gap-1.5 text-[#9a9898] transition hover:text-[#007aff]"
        onClick={() => setShow((v) => !v)}
      >
        <span className="text-[#007aff]">▤</span>
        <span>功能</span>
        {shortTokens && <span className="text-[#b5b2b2]">{shortTokens}</span>}
        <span className="text-[10px]">{show ? "▴" : "▾"}</span>
      </button>

      {/* 浮出面板：锚定按钮、absolute 定位——不遮挡底部输入 */}
      {show && (
        <div className="absolute left-0 top-full z-50 mt-1 max-h-[62vh] w-[min(88vw,42rem)] overflow-y-auto rounded-xl border border-[#e5e2e0] bg-[#fdfcfc] p-4 text-sm shadow-lg">
          <div className="mb-3 flex items-center justify-between">
            <span className="font-semibold text-[#201d1d]">本次请求信息</span>
            <button
              type="button"
              aria-label="关闭"
              className="flex h-7 w-7 items-center justify-center text-lg text-[#9a9898] hover:text-[#201d1d]"
              onClick={() => setShow(false)}
            >
              ×
            </button>
          </div>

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
          {requestData && <JsonView label="原始请求数据" data={requestData} />}
          {response !== undefined && response !== null && (
            <JsonView label="原始响应数据" data={response} />
          )}
          {!usage && !requestData && response == null && (
            <div className="text-[#9a9898]">本次请求暂无详细信息</div>
          )}
        </div>
      )}
    </div>
  );
}
