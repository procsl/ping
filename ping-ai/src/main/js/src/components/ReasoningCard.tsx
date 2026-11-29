/**
 * 思维链（opencode 风格）：「使用了 1 个 思考 ▾」轻量折叠行，
 * 与工具调用行同款；展开内容在自身下方撑开（正常文档流，不影响上方文字）。
 * 流式思考默认展开，结束后折叠。
 */

import { useEffect, useState } from "react";

type Props = {
  text: string;
  running: boolean;
};

export default function ReasoningCard({ text, running }: Props) {
  const [open, setOpen] = useState(running);

  useEffect(() => {
    if (running) setOpen(true);
    else if (text) setOpen(false);
  }, [running, text]);

  if (!text) return null;

  return (
    <div className="my-1.5 text-sm">
      <button
        type="button"
        className="inline-flex min-h-8 items-center gap-1.5 text-left text-[#6f6c6c] transition hover:text-[#201d1d]"
        onClick={() => setOpen((v) => !v)}
        aria-expanded={open}
      >
        {running ? (
          <span>
            使用了 1 个{" "}
            <strong className="font-semibold text-[#201d1d]">思考</strong> 中…
          </span>
        ) : (
          <span>
            使用了 1 个{" "}
            <strong className="font-semibold text-[#201d1d]">思考</strong>
          </span>
        )}
        <span className="text-xs text-[#9a9898]">{open ? "▴" : "▾"}</span>
      </button>
      {open && (
        <div className="reasoning-body mt-1 border-l-2 border-[#e5e2e0] py-1 pl-5 text-sm leading-relaxed text-[#6f6c6c]">
          {text}
          {running && <span className="caret ml-0.5" />}
        </div>
      )}
    </div>
  );
}
