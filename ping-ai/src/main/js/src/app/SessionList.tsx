/**
 * 会话列表：大号「新建会话」按钮 + 每行可见的删除按钮（opencode 风格清晰列表）。
 * 重命名 = 行内编辑（右键/长按菜单）；删除 = 确认弹窗（Q24 不可恢复）。
 * 确认层用 Portal 挂到 body——避免抽屉 transform 导致 fixed 定位错乱。
 */

import { useRef, useState } from "react";
import { createPortal } from "react-dom";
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
  const [menuId, setMenuId] = useState<number | null>(null);
  const [deleteError, setDeleteError] = useState<string | null>(null);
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
    const id = confirmId;
    if (id == null) return;
    setDeleteError(null);
    try {
      await onDelete(id);
      setConfirmId(null);
      setMenuId(null);
    } catch (e) {
      // 失败时保留弹层并提示（不再让状态静默卡死）
      setDeleteError(e instanceof Error ? e.message : "删除失败，请重试");
    }
  };

  // 长按（350ms）打开重命名菜单（删除已常驻可见，不必依赖长按）
  const onPointerDown = (id: number) => {
    pressTimer.current = window.setTimeout(() => setMenuId(id), 350);
  };
  const cancelPress = () => {
    if (pressTimer.current != null) {
      window.clearTimeout(pressTimer.current);
      pressTimer.current = null;
    }
  };

  const relativeTime = (date?: string) => {
    if (!date) return "";
    const diff = Date.now() - new Date(date).getTime();
    const m = Math.floor(diff / 60000);
    if (m < 1) return "刚刚";
    if (m < 60) return `${m} 分钟前`;
    const h = Math.floor(m / 60);
    if (h < 24) return `${h} 小时前`;
    return `${Math.floor(h / 24)} 天前`;
  };

  return (
    <div className="flex h-full flex-col bg-[#f8f7f7]">
      {/* 标题栏 + 大号新建按钮 */}
      <div className="border-b border-[#e5e2e0] px-3 py-3">
        <div className="mb-2 flex items-center justify-between text-[11px] uppercase tracking-wider text-[#9a9898]">
          <span>session / {sessions.length}</span>
        </div>
        <button
          type="button"
          className="flex min-h-11 w-full items-center justify-center gap-2 rounded-lg bg-[#007aff] px-4 text-sm font-medium text-white shadow-sm transition hover:bg-[#0056b3]"
          onClick={onCreate}
        >
          <span className="text-lg leading-none">+</span> 新建会话
        </button>
      </div>

      {/* 列表 */}
      <nav className="flex-1 overflow-y-auto" aria-label="会话列表">
        {sessions.length === 0 && (
          <div className="px-4 py-6 text-center text-xs text-[#9a9898]">
            暂无会话，发送首条消息将自动创建
          </div>
        )}
        {sessions.map((s, i) => {
          const active = s.id === currentId;
          return (
            <div
              key={s.id}
              className={`group relative flex items-center gap-2 border-l-2 py-2.5 pl-3 pr-2 transition ${
                active
                  ? "border-[#007aff] bg-[#007aff]/10"
                  : "border-transparent hover:bg-[#f0efef]"
              }`}
              onClick={() => {
                if (editingId !== s.id) pick(s.id);
              }}
              onPointerDown={(e) => {
                // 删除按钮不参与长按（避免菜单与确认层同时出现）
                if (
                  (e.target as HTMLElement).closest('[aria-label="删除会话"]')
                )
                  return;
                onPointerDown(s.id);
              }}
              onPointerUp={cancelPress}
              onPointerLeave={cancelPress}
              onContextMenu={(e) => {
                e.preventDefault();
                setMenuId(menuId === s.id ? null : s.id);
              }}
            >
              <div className="min-w-0 flex-1">
                {editingId === s.id ? (
                  <input
                    autoFocus
                    className="w-full rounded border border-[#007aff]/60 px-1 py-1 text-sm outline-none"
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
                      <span className="shrink-0 text-[11px] text-[#b5b2b2]">
                        {String(i + 1).padStart(2, "0")}
                      </span>
                      <span className="truncate text-sm text-[#2d2a2a]">
                        {s.title?.trim() || "新会话"}
                      </span>
                    </div>
                    <div className="mt-0.5 text-xs text-[#9a9898]">
                      {relativeTime(s.create_date)}
                    </div>
                  </>
                )}
              </div>

              {/* 删除按钮：常驻可见（不再依赖 hover/长按） */}
              {editingId !== s.id && (
                <button
                  type="button"
                  aria-label="删除会话"
                  title="删除会话"
                  className="flex h-9 w-9 shrink-0 items-center justify-center rounded-lg text-[#9a9898] transition hover:bg-[#d70015]/10 hover:text-[#d70015]"
                  onClick={(e) => {
                    e.stopPropagation();
                    cancelPress();
                    setConfirmId(s.id);
                  }}
                >
                  ×
                </button>
              )}

              {/* 长按/右键菜单：重命名（删除已常驻） */}
              {menuId === s.id && editingId !== s.id && (
                <div
                  className="absolute right-2 top-full z-20 w-24 overflow-hidden rounded-lg border border-[#e5e2e0] bg-white shadow-lg"
                  onClick={(e) => e.stopPropagation()}
                >
                  <button
                    type="button"
                    className="block w-full px-3 py-2 text-left text-sm text-[#3a3737] hover:bg-[#f0efef]"
                    onClick={() => startRename(s)}
                  >
                    重命名
                  </button>
                </div>
              )}
            </div>
          );
        })}
      </nav>

      {/* 删除确认弹层：Portal 挂到 body，脱离抽屉 transform（否则 fixed 相对抽屉定位会错位） */}
      {confirmId != null &&
        createPortal(
          <div className="fixed inset-0 z-[100] flex items-center justify-center p-4">
            <div
              className="absolute inset-0 bg-black/30"
              onClick={() => {
                setConfirmId(null);
                setDeleteError(null);
              }}
            />
            <div className="relative w-full max-w-xs rounded-xl border border-[#e5e2e0] bg-white p-5 shadow-xl">
              <div className="mb-4 text-sm text-[#201d1d]">
                确定删除这个会话？此操作不可恢复。
              </div>
              {deleteError && (
                <div className="mb-3 rounded-lg bg-[#d70015]/10 px-3 py-2 text-xs text-[#d70015]">
                  {deleteError}
                </div>
              )}
              <div className="flex justify-end gap-2">
                <button
                  type="button"
                  className="rounded-lg px-3 py-2 text-sm text-[#6f6c6c] hover:bg-[#f0efef]"
                  onClick={() => {
                    setConfirmId(null);
                    setDeleteError(null);
                  }}
                >
                  取消
                </button>
                <button
                  type="button"
                  className="rounded-lg bg-[#d70015] px-3 py-2 text-sm font-medium text-white hover:bg-[#b50012]"
                  onClick={() => void doDelete()}
                >
                  删除
                </button>
              </div>
            </div>
          </div>,
          document.body,
        )}
    </div>
  );
}
