/**
 * 消息功能列表（2026-11-29）：每条助手消息下的功能入口区，
 * 将来可扩展更多功能，当前只有一个「请求 / 响应」按钮——
 * 点击弹出 Modal 展示本次请求的消耗明细与原始请求/响应 JSON。
 *
 * 原 ▤ N tokens ▾ 文档流 chip 改为弹出面板（不影响消息流布局）。
 */

import { useState } from "react";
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
    <div className="flex items-center justify-between gap-3 py-1.5">
      <span className="text-[#6f6c6c]">{label}</span>
      <span
        className={
          strong ? "text-sm font-semibold text-[#201d1d]" : "text-[#3a3737]"
        }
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
  const [showDetail, setShowDetail] = useState(false);

  if (!usage && !response && !requestData) return null;

  // 缓存命中占比
  const prompt = usage?.prompt_tokens;
  const cached = usage?.cached_tokens;
  const cachePct =
    prompt && prompt > 0 && cached != null
      ? Math.min(100, (cached / prompt) * 100)
      : null;

  return (
    <>
      {/* 功能列表（可继续追加按钮） */}
      <div className="mt-1 flex flex-wrap items-center gap-2 text-xs text-[#9a9898]">
        <span>功能</span>
        <button
          type="button"
          className="inline-flex min-h-8 items-center gap-1.5 rounded-lg border border-[#e5e2e0] bg-[#f8f7f7] px-3 py-1 text-sm text-[#6f6c6c] transition hover:border-[#007aff]/50 hover:text-[#007aff]"
          onClick={() => setShowDetail(true)}
        >
          ▤ 请求 / 响应
        </button>
        {usage?.total_tokens != null && (
          <span className="text-[#9a9898]">
            {usage.total_tokens.toLocaleString()} tokens
          </span>
        )}
      </div>

      {/* 弹出面板：本次请求信息 */}
      {showDetail && (
        <div className="fixed inset-0 z-50 flex items-end justify-center md:items-center">
          <div
            className="absolute inset-0 bg-black/30"
            onClick={() => setShowDetail(false)}
          />
          <div className="relative flex max-h-[85dvh] w-full max-w-2xl flex-col overflow-hidden rounded-t-2xl border border-[#e5e2e0] bg-[#fdfcfc] md:rounded-2xl">
            <div className="flex shrink-0 items-center justify-between border-b border-[#e5e2e0] px-4 py-3">
              <span className="text-sm font-semibold text-[#201d1d]">
                本次请求信息
              </span>
              <button
                type="button"
                aria-label="关闭"
                className="flex h-8 w-8 items-center justify-center text-lg text-[#9a9898] hover:text-[#201d1d]"
                onClick={() => setShowDetail(false)}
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
                    <div className="py-1.5">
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
