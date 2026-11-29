/**
 * 工具调用卡片（opencode 风格）：「使用了 1 个 XXX ▾」轻量折叠行——
 * 展开只在自身下方撑开内容（正常文档流，不影响上方文字），无外框包裹。
 * ask_user 特殊：直接展示「模型提问 + 你的回答」（历史回看可见）。
 */

import { useState } from "react";
import type { ToolRun } from "../transport/aiTransport";

type Props = {
  tool: ToolRun;
};

/** 从工具参数 JSON 里取 question（ask_user） */
function askQuestion(argsText: string): string {
  try {
    const q = (JSON.parse(argsText) as { question?: string }).question;
    return typeof q === "string" ? q : "";
  } catch {
    return "";
  }
}

/** 工具显示名：execute_shell → Shell / read_file → 读取 */
function displayName(name: string): string {
  const map: Record<string, string> = {
    execute_shell: "Shell",
    getCurrentTime: "时间",
    ask_user: "提问",
    read_file: "读取",
    write_file: "写入",
    edit_file: "编辑",
  };
  return map[name] ?? name;
}

export default function ToolCallCard({ tool }: Props) {
  const [expanded, setExpanded] = useState(false);

  // ask_user：问答直接可见（历史回看核心需求）
  if (tool.toolName === "ask_user") {
    const question = askQuestion(tool.argsText);
    return (
      <div className="my-1.5 text-sm">
        <div className="flex items-center gap-1.5 text-[#6f6c6c]">
          <span className="text-[#007aff]">❓</span>
          <span>模型提问</span>
        </div>
        {question && (
          <div className="whitespace-pre-wrap break-words py-1 pl-5 text-[#201d1d]">
            {question}
          </div>
        )}
        {tool.result !== undefined && (
          <div className="border-l-2 border-[#e5e2e0] py-1 pl-5 text-sm text-[#6f6c6c]">
            <span className="text-[#9a9898]">你的回答：</span>
            <span className="whitespace-pre-wrap break-words text-[#201d1d]">
              {tool.result}
            </span>
          </div>
        )}
      </div>
    );
  }

  const label =
    tool.status === "running"
      ? `使用了 1 个 ${displayName(tool.toolName)} …`
      : `使用了 1 个 ${displayName(tool.toolName)}`;

  return (
    <div className="my-1.5 text-sm">
      {/* 折叠行：轻量、无外框，点击后仅下方内容撑开 */}
      <button
        type="button"
        className="inline-flex min-h-8 items-center gap-1.5 text-left text-[#6f6c6c] transition hover:text-[#201d1d]"
        onClick={() => setExpanded((v) => !v)}
        aria-expanded={expanded}
      >
        <span
          className={
            tool.status === "running"
              ? "animate-pulse text-[#007aff]"
              : "text-[#248a3d]"
          }
        >
          {tool.status === "running" ? "⟳" : "✓"}
        </span>
        <span>{label}</span>
        <span className="text-xs text-[#9a9898]">{expanded ? "▴" : "▾"}</span>
      </button>
      {/* 展开内容：正常文档流，只把下方内容挤开，不影响上方 */}
      {expanded && (
        <div className="mt-1 border-l-2 border-[#e5e2e0] py-1 pl-5 text-xs">
          <div className="mb-1 text-[#9a9898]">参数</div>
          <pre className="mb-2 whitespace-pre-wrap break-all text-[#201d1d]">
            {formatJson(tool.argsText)}
          </pre>
          <div className="mb-1 text-[#9a9898]">结果</div>
          <pre className="whitespace-pre-wrap break-all text-[#201d1d]">
            {tool.status === "running" ? "执行中…" : (tool.result ?? "")}
          </pre>
        </div>
      )}
    </div>
  );
}

/** args 是 JSON 字符串，尽量格式化展示 */
function formatJson(text: string): string {
  try {
    return JSON.stringify(JSON.parse(text), null, 2);
  } catch {
    return text || "{}";
  }
}
