/**
 * 主页 / 空态（参考 opencode 应用首页）：
 * 品牌区（图标 + 标题 + 副标题）+ 功能入口卡片 + 建议问题列表。
 * 有会话时显示建议，无会话时引导新建/输入。
 */

type Props = {
  hasSession: boolean;
  onPick?: (text: string) => void;
};

const SUGGESTIONS = [
  { icon: "⌘", text: "介绍一下你自己" },
  { icon: "✎", text: "帮我写一段周报" },
  { icon: "◈", text: "杭州有什么好玩的？" },
];

export default function EmptyState({ hasSession, onPick }: Props) {
  return (
    <div className="flex h-full flex-col justify-center px-5 py-8">
      {/* 品牌区 */}
      <div className="mb-8 text-center">
        <div className="mx-auto mb-4 flex h-14 w-14 items-center justify-center rounded-2xl bg-[#007aff] font-mono text-xl font-bold text-white">
          P
        </div>
        <div className="text-lg font-semibold tracking-wide text-[#201d1d]">
          PING AI AGENT
        </div>
        <div className="mt-1 text-xs text-[#9a9898]">
          基于大模型的智能助手 · 支持文件、命令与工具调用
        </div>
      </div>

      {/* 功能入口卡片（参考 opencode 的会话/更改/更多 tab 风格） */}
      <div className="mx-auto mb-6 grid w-full max-w-md grid-cols-3 gap-2">
        {[
          { label: "会话", desc: "多轮对话" },
          { label: "工具", desc: "命令与文件" },
          { label: "配置", desc: "模型与提示词" },
        ].map((f) => (
          <div
            key={f.label}
            className="rounded-xl border border-[#e5e2e0] bg-white px-2 py-3 text-center"
          >
            <div className="text-sm font-medium text-[#007aff]">{f.label}</div>
            <div className="mt-0.5 text-[11px] text-[#9a9898]">{f.desc}</div>
          </div>
        ))}
      </div>

      {/* 建议问题 / 引导 */}
      {hasSession && onPick ? (
        <div className="mx-auto w-full max-w-md">
          <div className="mb-2 text-xs font-medium text-[#9a9898]">
            试试这样问
          </div>
          <div className="flex flex-col gap-2">
            {SUGGESTIONS.map((s) => (
              <button
                key={s.text}
                type="button"
                className="flex min-h-11 items-center gap-3 rounded-xl border border-[#e5e2e0] bg-white px-4 py-2.5 text-left text-sm text-[#3a3737] transition hover:border-[#007aff]/50 hover:text-[#201d1d]"
                onClick={() => onPick(s.text)}
              >
                <span className="text-[#007aff]">{s.icon}</span>
                {s.text}
              </button>
            ))}
          </div>
        </div>
      ) : (
        <div className="mx-auto w-full max-w-md rounded-xl border border-[#e5e2e0] bg-white px-4 py-4 text-center text-sm text-[#6f6c6c]">
          点击左上角 <span className="text-[#007aff]">☰</span> 选择会话，
          <br />
          或直接在下方输入开始新对话
        </div>
      )}
    </div>
  );
}
