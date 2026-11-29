/**
 * 模型提问卡片（ask 帧，2026-11-27 状态机）：消息流内渲染，
 * 未答态：问题 + 输入框（发送/跳过）；已答态：✓ 回答文本（模型继续生成时保留）。
 * 数据在 transport 内存（Q44），答完后模型经 Answer 事件继续。
 */

import { useState } from "react";
import type { PendingAsk } from "../transport/aiTransport";

type Props = {
  ask: PendingAsk;
  onAnswer: (text: string) => void;
};

export default function AskCard({ ask, onAnswer }: Props) {
  const [text, setText] = useState("");

  if (ask.answered != null) {
    return (
      <div className="my-2 overflow-hidden rounded-[4px] border border-[#30d158]/30 bg-[#30d158]/10 ">
        <div className="flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-[#30d158]">
          ✓ 已回答
        </div>
        <div className="whitespace-pre-wrap break-words px-3 pb-2.5 text-sm text-[#e0dddd]">
          {ask.answered}
        </div>
      </div>
    );
  }

  const submit = () => onAnswer(text);
  const skip = () => onAnswer("");

  return (
    <div className="my-2 overflow-hidden rounded-[4px] border border-[#007aff]/30 bg-[#007aff]/10 ">
      <div className="flex items-center gap-1.5 px-3 py-2 text-xs font-medium text-[#5aa9ff]">
        ❓ 模型向你提问
      </div>
      <div className="whitespace-pre-wrap break-words px-3 pb-2 text-sm text-[#e0dddd]">
        {ask.question}
      </div>
      <div className="flex items-end gap-2 px-3 pb-3">
        <textarea
          value={text}
          onChange={(e) => setText(e.target.value)}
          onKeyDown={(e) => {
            if (e.key === "Enter" && !e.shiftKey) {
              e.preventDefault();
              submit();
            }
          }}
          rows={2}
          placeholder="输入回答，回车发送…"
          className="min-h-9 flex-1 resize-none rounded-[4px] border border-[#383232] bg-[#252222] px-2.5 py-1.5 text-sm leading-5 text-[#f0eeee] outline-none transition focus:border-[#007aff]/50 focus:ring-2 focus:ring-[#007aff]/20"
        />
        <button
          type="button"
          className="min-h-9 shrink-0 rounded-[4px] bg-[#007aff] px-3 py-1.5 text-sm font-medium text-[#fdfcfc] transition hover:bg-[#0066d9] active:scale-95"
          onClick={submit}
        >
          回答
        </button>
        <button
          type="button"
          className="min-h-9 shrink-0 rounded-[4px] border border-[#383232] bg-[#252222] px-3 py-1.5 text-sm text-[#9a9898] transition hover:bg-[#252222] active:scale-95"
          onClick={skip}
        >
          跳过
        </button>
      </div>
    </div>
  );
}
