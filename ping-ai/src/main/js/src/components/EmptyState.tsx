/**
 * 空态（opencode terminal 风格）：ASCII 标题 + 命令提示，不卡片化。
 */

type Props = {
  hasSession: boolean;
  onPick?: (text: string) => void;
};

const SUGGESTIONS = ["介绍一下你自己", "帮我写一段周报", "杭州有什么好玩的？"];

export default function EmptyState({ hasSession, onPick }: Props) {
  return (
    <div className="flex h-full flex-col items-center justify-center px-6 text-center">
      <div className="mb-5 select-none font-mono text-lg font-bold tracking-[0.25em] text-[#007aff]">
        PING / AI AGENT
      </div>
      <div className="mb-2 text-sm text-[#fdfcfc]">
        {hasSession ? "开始对话" : "选择或新建一个会话"}
      </div>
      <div className="mb-5 text-xs text-[#7a7777]">
        {hasSession
          ? "输入问题回车发送 · 支持图片、语音与工具调用"
          : "点击左上角 ☰ 管理会话，或直接在下方输入"}
      </div>
      {hasSession && onPick && (
        <div className="flex flex-col gap-1.5">
          {SUGGESTIONS.map((s) => (
            <button
              key={s}
              type="button"
              className="border border-[#383232] px-3 py-1.5 text-left text-xs text-[#9a9898] transition hover:border-[#007aff]/50 hover:text-[#fdfcfc]"
              onClick={() => onPick(s)}
            >
              <span className="mr-2 text-[#007aff]">›</span>
              {s}
            </button>
          ))}
        </div>
      )}
    </div>
  );
}
