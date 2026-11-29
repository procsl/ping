/**
 * 会话列表（Q51.2）：标题（空显「新会话」）+ 相对时间；
 * 重命名 = 行内编辑；删除 = 确认弹窗（Q24 不可恢复）；新建 = 顶部「+ 新建」。
 * 桌面悬浮图标操作，移动端长按菜单（Q53.1）。
 */

import { useRef, useState } from "react";
import type { Session } from "../hooks/useSessions";

type Props = {
  sessions: Session[];
  currentId: number | null;
  onSelect: (id: number) => void;
  onCreate: () => void;
  onRename: (id: number, title: string) => Promise<void>;
  onDelete: (id: number) => Promise<void>;
  /** 移动端抽屉里点击后收起抽屉 */
  onPicked?: () => void;
};

export default function SessionList({
  sessions,
  currentId,
  onSelect,
  onCreate,
  onRename,
  onDelete,
  onPicked,
}: Props) {
  const [editingId, setEditingId] = useState<number | null>(null);
  const [draftTitle, setDraftTitle] = useState("");
  const [confirmId, setConfirmId] = useState<number | null>(null);
  const [menuId, setMenuId] = useState<number | null>(null); // 移动端长按菜单
  const pressTimer = useRef<number | null>(null);

  const pick = (id: number) => {
    onSelect(id);
    onPicked?.();
  };

  const startRename = (s: Session) => {
    setEditingId(s.id);
    setDraftTitle(s.title ?? "");
    setMenuId(null);
  };

  const commitRename = async () => {
    if (editingId == null) return;
    const title = draftTitle.trim();
    setEditingId(null);
    if (title) await onRename(editingId, title);
  };

  const doDelete = async () => {
    if (confirmId == null) return;
    await onDelete(confirmId);
    setConfirmId(null);
    setMenuId(null);
  };

  // 移动端长按（Q53.1）：350ms 触发菜单
  const onPointerDown = (id: number) => {
    pressTimer.current = window.setTimeout(() => setMenuId(id), 350);
  };
  const cancelPress = () => {
    if (pressTimer.current != null) {
      window.clearTimeout(pressTimer.current);
      pressTimer.current = null;
    }
  };

  return (
    <div className="flex h-full flex-col bg-[#1f1c1c]">
      {/* terminal 风格标题栏 */}
      <div className="border-b border-[#383232] px-3 py-2.5">
        <div className="flex items-center justify-between text-[11px] uppercase tracking-wider text-[#7a7777]">
          <span>session / {sessions.length}</span>
          <button
            type="button"
            className="text-[#007aff] transition hover:text-[#5aa9ff]"
            onClick={onCreate}
            aria-label="新建会话"
          >
            + new
          </button>
        </div>
      </div>

      {/* 列表 */}
      <nav className="flex-1 overflow-y-auto" aria-label="会话列表">
        {sessions.length === 0 && (
          <div className="px-4 py-6 text-center text-xs text-[#7a7777]">
            暂无会话，发送首条消息将自动创建
          </div>
        )}
        {sessions.map((s, i) => {
          const active = s.id === currentId;
          return (
            <div
              key={s.id}
              className={`group relative cursor-pointer border-l-2 px-3 py-2 transition ${
                active
                  ? "border-[#007aff] bg-[#007aff]/10"
                  : "border-transparent hover:bg-[#2e2a2a]"
              }`}
              onClick={() => {
                if (editingId !== s.id) pick(s.id);
              }}
              onPointerDown={() => onPointerDown(s.id)}
              onPointerUp={cancelPress}
              onPointerLeave={cancelPress}
              onContextMenu={(e) => {
                e.preventDefault();
                setMenuId(menuId === s.id ? null : s.id);
              }}
            >
              {editingId === s.id ? (
                <input
                  autoFocus
                  className="w-full rounded border border-[#007aff]/60 px-1 py-0.5 text-sm outline-none"
                  value={draftTitle}
                  onChange={(e) => setDraftTitle(e.target.value)}
                  onClick={(e) => e.stopPropagation()}
                  onBlur={() => void commitRename()}
                  onKeyDown={(e) => {
                    if (e.key === "Enter") void commitRename();
                    if (e.key === "Escape") setEditingId(null);
                  }}
                />
              ) : (
                <>
                  <div className="flex items-baseline gap-2">
                    <span className="shrink-0 text-[11px] text-[#5a5757]">
                      {String(i + 1).padStart(2, "0")}
                    </span>
                    <span className="truncate text-sm text-[#f0eeee]">
                      {s.title?.trim() || "新会话"}
                    </span>
                  </div>
                  <div className="mt-0.5 text-xs text-[#7a7777]">
                    {relativeTime(s.create_date)}
                  </div>
                </>
              )}

              {/* 桌面：悬浮图标（group-hover 显示）；移动端：长按菜单 */}
              {editingId !== s.id && (
                <div
                  className="absolute right-2 top-1/2 hidden -translate-y-1/2 gap-1 group-hover:flex"
                  onClick={(e) => e.stopPropagation()}
                >
                  <IconButton label="重命名" onClick={() => startRename(s)}>
                    ✎
                  </IconButton>
                  <IconButton
                    label="删除"
                    danger
                    onClick={() => setConfirmId(s.id)}
                  >
                    🗑
                  </IconButton>
                </div>
              )}

              {/* 移动端长按菜单（Q53.1） */}
              {menuId === s.id && editingId !== s.id && (
                <div
                  className="absolute right-2 top-full z-20 w-28 overflow-hidden rounded-[4px] border border-[#383232] bg-[#252222] group-hover:hidden"
                  onClick={(e) => e.stopPropagation()}
                >
                  <button
                    type="button"
                    className="block w-full px-3 py-2 text-left text-sm hover:bg-[#252222]"
                    onClick={() => startRename(s)}
                  >
                    重命名
                  </button>
                  <button
                    type="button"
                    className="block w-full px-3 py-2 text-left text-sm text-[#ff453a] hover:bg-[#ff453a]/10"
                    onClick={() => {
                      setConfirmId(s.id);
                      setMenuId(null);
                    }}
                  >
                    删除
                  </button>
                </div>
              )}
            </div>
          );
        })}
      </nav>

      {/* 删除确认（Q24：不可恢复） */}
      {confirmId != null && (
        <div
          className="fixed inset-0 z-40 flex items-center justify-center bg-black/40 p-6"
          onClick={() => setConfirmId(null)}
          role="presentation"
        >
          <div
            className="w-full max-w-xs rounded-[4px] bg-[#252222] p-5 "
            onClick={(e) => e.stopPropagation()}
            role="dialog"
            aria-modal="true"
            aria-label="确认删除会话"
          >
            <div className="mb-1 text-base font-medium text-[#f0eeee]">
              删除会话？
            </div>
            <div className="mb-4 text-sm text-[#9a9898]">
              历史消息将一并删除且不可恢复。
            </div>
            <div className="flex justify-end gap-2">
              <button
                type="button"
                className="rounded-[4px] px-3 py-1.5 text-sm text-[#b5b2b2] hover:bg-[#2e2a2a]"
                onClick={() => setConfirmId(null)}
              >
                取消
              </button>
              <button
                type="button"
                className="rounded-[4px] bg-[#ff453a] px-3 py-1.5 text-sm font-medium text-[#fdfcfc] hover:bg-[#d9362f]"
                onClick={() => void doDelete()}
              >
                删除
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}

function IconButton({
  label,
  danger,
  onClick,
  children,
}: {
  label: string;
  danger?: boolean;
  onClick: () => void;
  children: React.ReactNode;
}) {
  return (
    <button
      type="button"
      aria-label={label}
      title={label}
      className={`h-6 w-6 rounded text-xs leading-none ${
        danger
          ? "text-[#7a7777] hover:bg-[#ff453a]/10 hover:text-[#ff453a]"
          : "text-[#7a7777] hover:bg-[#2e2a2a] hover:text-[#e0dddd]"
      }`}
      onClick={onClick}
    >
      {children}
    </button>
  );
}

/** 相对时间（Q51.2：相对时间显示） */
function relativeTime(date?: string): string {
  if (!date) return "";
  const t = new Date(date).getTime();
  if (Number.isNaN(t)) return "";
  const diff = Date.now() - t;
  const min = Math.floor(diff / 60_000);
  if (min < 1) return "刚刚";
  if (min < 60) return `${min} 分钟前`;
  const hour = Math.floor(min / 60);
  if (hour < 24) return `${hour} 小时前`;
  const day = Math.floor(hour / 24);
  if (day < 30) return `${day} 天前`;
  const d = new Date(t);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}-${String(d.getDate()).padStart(2, "0")}`;
}
