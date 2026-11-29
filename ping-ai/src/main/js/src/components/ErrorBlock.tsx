/**
 * 错误块（Q55）：WS error 在消息流内渲染（红框 + 文案 + code），不出 toast。
 * CONTEXT_OVERFLOW 文案固定 + 新建会话按钮（Q55/Q37）。
 */

import type { AiError } from "../transport/aiTransport";

type Props = {
  error: AiError;
  /** CONTEXT_OVERFLOW 时「新建会话」动作 */
  onNewSession?: () => void;
};

export default function ErrorBlock({ error, onNewSession }: Props) {
  const isOverflow = error.code === "CONTEXT_OVERFLOW";
  const isStream = error.code === "STREAM_INTERRUPTED";
  return (
    <div
      className={`message-column my-3 rounded-[4px] border px-4 py-3 text-sm ${
        isStream
          ? "border-[#ff9f0a]/30 bg-[#ff9f0a]/10 text-[#ffb340]"
          : "border-[#ff453a]/30 bg-[#ff453a]/10 text-[#ff6b63]"
      }`}
      role="alert"
    >
      <div className="flex items-start gap-2">
        <span className="mt-0.5 font-bold">{isStream ? "⚠" : "✕"}</span>
        <div className="flex-1">
          <div>
            {isOverflow ? "上下文已超出模型上限，请新建会话" : error.message}
          </div>
          <div className="mt-1 text-xs opacity-60">
            错误码：{error.code}
            {isStream ? " · 上方已生成内容可继续查看，建议缩短问题后重试" : ""}
          </div>
        </div>
        {isOverflow && onNewSession && (
          <button
            type="button"
            className="shrink-0 rounded-[4px] bg-[#ff453a] px-3 py-1.5 text-xs font-medium text-[#fdfcfc] hover:bg-[#d9362f]"
            onClick={onNewSession}
          >
            新建会话
          </button>
        )}
      </div>
    </div>
  );
}
