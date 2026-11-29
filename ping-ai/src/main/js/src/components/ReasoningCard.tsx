/**
 * 思维链（opencode 风格）：「已思考 · N 字 ▾」轻量折叠行——
 * 展开内容在自身下方撑开（正常文档流，不影响上方文字），无外框包裹。
 * 流式思考默认展开，结束后折叠；尊重 prefers-reduced-motion。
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

  const summary = running ? "思考中…" : `已思考 · ${text.length} 字`;

  return (
    <div className="my-1.5 text-sm">
      <button
        type="button"
        className="inline-flex min-h-8 items-center gap-1.5 text-left text-[#6f6c6c] transition hover:text-[#201d1d]"
        onClick={() => setOpen((v) => !v)}
        aria-expanded={open}
      >
        <span
          className={
            running ? "animate-pulse text-[#007aff]" : "text-[#9a9898]"
          }
        >
          🧠
        </span>
        <span>{summary}</span>
        <span className="text-xs text-[#9a9898]">{open ? "▴" : "▾"}</span>
      </button>
      {open && (
        <div className="reasoning-body mt-1 border-l-2 border-[#e5e2e0] py-1 pl-5 text-sm italic leading-relaxed text-[#6f6c6c]">
          {text}
          {running && <span className="caret ml-0.5 not-italic" />}
        </div>
      )}
    </div>
  );
}
