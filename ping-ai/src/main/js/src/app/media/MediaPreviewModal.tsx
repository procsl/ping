import {useEffect, useRef, useState, type ReactNode} from "react";
import {ModalShell, iconButtonClassName} from "../ui";
import {
    AudioIcon,
    ChevronLeftIcon,
    ChevronRightIcon,
    CloseIcon,
    DownloadIcon,
    FileTextIcon,
    ImageIcon,
    RotateCwIcon,
    VideoIcon,
    ZoomInIcon,
    ZoomOutIcon,
} from "../icons";
import {formatFileSize} from "./mediaTypes";
import {downloadMedia} from "./download";
import {mediaKindOf, type PreviewItem} from "./mediaTypes";

type Props = {
    items: PreviewItem[];
    index: number;
    onIndexChange: (index: number) => void;
    onClose: () => void;
};

export default function MediaPreviewModal({items, index, onIndexChange, onClose}: Props) {
    const current = items[index] ?? items[0];
    const kind = mediaKindOf(current?.contentType, `${current?.name ?? ""} ${current?.url ?? ""}`);
    const count = items.length;

    useEffect(() => {
        const handleKey = (event: KeyboardEvent) => {
            if (event.key === "ArrowLeft" && count > 1) {
                event.preventDefault();
                onIndexChange((index - 1 + count) % count);
            } else if (event.key === "ArrowRight" && count > 1) {
                event.preventDefault();
                onIndexChange((index + 1) % count);
            }
        };
        document.addEventListener("keydown", handleKey);
        return () => document.removeEventListener("keydown", handleKey);
    }, [count, index, onIndexChange]);

    if (!current) {
        return null;
    }

    const typeLabel = kind === "image" ? "图片" : kind === "video" ? "视频" : kind === "audio" ? "音频"
        : kind === "pdf" ? "PDF" : "文件";
    const subtitleParts = [typeLabel, current.size ? formatFileSize(current.size) : "", count > 1 ? `${index + 1} / ${count}` : ""]
        .filter(Boolean).join(" · ");

    return (
        <ModalShell
            open
            onClose={onClose}
            mobileSheet={false}
            ariaLabel="媒体预览"
            className="max-w-[min(1120px,95vw)] h-[min(88vh,880px)]"
        >
            <header className="flex shrink-0 items-center gap-3 border-b border-[var(--border)] bg-[var(--bg-surface)] px-4 py-2.5 sm:px-4 sm:py-3">
                <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-[8px] border border-[var(--border)] bg-[var(--bg-deep)] text-[var(--fg-muted)]">
                    {kind === "image" ? <ImageIcon className="h-4 w-4"/>
                        : kind === "video" ? <VideoIcon className="h-4 w-4"/>
                            : kind === "audio" ? <AudioIcon className="h-4 w-4"/>
                                : <FileTextIcon className="h-4 w-4"/>}
                </span>
                <div className="min-w-0 flex-1">
                    <div className="truncate text-[14px] font-medium leading-5 text-[var(--fg)]" title={current.name || current.url}>
                        {current.name || `${typeLabel}预览`}
                    </div>
                    <div className="truncate text-[11px] leading-4 text-[var(--fg-muted)]">{subtitleParts}</div>
                </div>
                {count > 1 && (
                    <div className="hidden items-center gap-0.5 sm:flex">
                        <button
                            type="button"
                            aria-label="上一个媒体"
                            onClick={() => onIndexChange((index - 1 + count) % count)}
                            className={iconButtonClassName("sm")}
                        >
                            <ChevronLeftIcon className="h-4 w-4"/>
                        </button>
                        <button
                            type="button"
                            aria-label="下一个媒体"
                            onClick={() => onIndexChange((index + 1) % count)}
                            className={iconButtonClassName("sm")}
                        >
                            <ChevronRightIcon className="h-4 w-4"/>
                        </button>
                    </div>
                )}
                <button
                    type="button"
                    onClick={() => void downloadMedia(current)}
                    className="flex h-8 items-center gap-1.5 rounded-[6px] px-2 text-[12px] font-medium text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
                    title="下载文件（不会跳转页面）"
                >
                    <DownloadIcon className="h-4 w-4"/>
                    <span className="hidden sm:inline">下载</span>
                </button>
                <button
                    type="button"
                    aria-label="关闭媒体预览"
                    onClick={onClose}
                    className={iconButtonClassName("sm")}
                >
                    <CloseIcon className="h-4 w-4"/>
                </button>
            </header>
            <div className="min-h-0 flex-1 overflow-hidden">
                {kind === "image" && <ImageStage url={current.url} name={current.name}/>}
                {kind === "video" && (
                    <div className="flex h-full w-full items-center justify-center bg-black p-2 sm:p-3">
                        <video
                            key={current.url}
                            src={current.url}
                            controls
                            autoPlay
                            playsInline
                            className="h-full w-full object-contain"
                            aria-label={current.name || "视频播放器"}
                        />
                    </div>
                )}
                {kind === "audio" && (
                    <div className="flex h-full w-full flex-col items-center justify-center gap-5 bg-[var(--bg-deep)] px-6">
                        <div className="flex h-20 w-20 items-center justify-center rounded-full border border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg-muted)]">
                            <AudioIcon className="h-10 w-10"/>
                        </div>
                        <div className="max-w-md text-center text-[14px] font-medium text-[var(--fg)] break-words">
                            {current.name || "音频文件"}
                        </div>
                        <audio
                            key={current.url}
                            src={current.url}
                            controls
                            autoPlay
                            preload="metadata"
                            className="w-full max-w-[440px]"
                            aria-label={current.name || "音频播放器"}
                        />
                    </div>
                )}
                {kind === "pdf" && (
                    <iframe
                        key={current.url}
                        src={current.url}
                        title={current.name || "PDF 预览"}
                        className="h-full w-full border-0 bg-white"
                    />
                )}
                {kind === "other" && (
                    <div className="flex h-full flex-col items-center justify-center gap-3 px-6 text-center">
                        <FileTextIcon className="h-10 w-10 text-[var(--fg-muted)]"/>
                        <p className="text-[14px] text-[var(--fg)]">{current.name || "该文件不支持在线预览"}</p>
                        <button
                            type="button"
                            onClick={() => void downloadMedia(current)}
                            className="inline-flex h-8 items-center gap-1.5 rounded-[6px] bg-[var(--contrast-bg)] px-3 text-[12px] text-[var(--contrast-fg)]"
                        >
                            <DownloadIcon className="h-3.5 w-3.5"/>
                            下载文件
                        </button>
                    </div>
                )}
            </div>
        </ModalShell>
    );
}

type Transform = {scale: number; x: number; y: number; rotation: number};

function ImageStage({url, name}: {url: string; name?: string}) {
    const [transform, setTransform] = useState<Transform>({scale: 1, x: 0, y: 0, rotation: 0});
    const [failed, setFailed] = useState(false);
    const stageRef = useRef<HTMLDivElement>(null);
    const dragRef = useRef<{startX: number; startY: number; baseX: number; baseY: number} | null>(null);

    useEffect(() => {
        setTransform({scale: 1, x: 0, y: 0, rotation: 0});
        setFailed(false);
    }, [url]);

    useEffect(() => {
        const stage = stageRef.current;
        if (!stage) {
            return;
        }
        const onWheel = (event: WheelEvent) => {
            event.preventDefault();
            const factor = event.deltaY < 0 ? 1.12 : 1 / 1.12;
            const rect = stage.getBoundingClientRect();
            const mx = event.clientX - (rect.left + rect.width / 2);
            const my = event.clientY - (rect.top + rect.height / 2);
            setTransform(prev => {
                const nextScale = Math.min(8, Math.max(0.2, prev.scale * factor));
                const ratio = nextScale / prev.scale;
                return {
                    ...prev,
                    scale: nextScale,
                    x: mx - (mx - prev.x) * ratio,
                    y: my - (my - prev.y) * ratio,
                };
            });
        };
        stage.addEventListener("wheel", onWheel, {passive: false});
        return () => stage.removeEventListener("wheel", onWheel);
    }, []);

    useEffect(() => {
        const onKey = (event: KeyboardEvent) => {
            if (event.key === "+" || event.key === "=") {
                setTransform(prev => ({...prev, scale: Math.min(8, prev.scale * 1.2)}));
            } else if (event.key === "-") {
                setTransform(prev => ({...prev, scale: Math.max(0.2, prev.scale / 1.2)}));
            } else if (event.key === "0") {
                setTransform(prev => ({...prev, scale: 1, x: 0, y: 0}));
            }
        };
        document.addEventListener("keydown", onKey);
        return () => document.removeEventListener("keydown", onKey);
    }, []);

    const zoomBy = (factor: number) => {
        setTransform(prev => ({...prev, scale: Math.min(8, Math.max(0.2, prev.scale * factor))}));
    };

    return (
        <div
            ref={stageRef}
            className="group/stage relative h-full w-full touch-none select-none overflow-hidden bg-[#111]"
            style={{cursor: transform.scale > 1 ? "grab" : "default"}}
            onDoubleClick={() => {
                setTransform(prev => prev.scale > 1
                    ? {...prev, scale: 1, x: 0, y: 0}
                    : {...prev, scale: 2});
            }}
            onPointerDown={event => {
                if (event.button !== 0) {
                    return;
                }
                event.currentTarget.setPointerCapture(event.pointerId);
                dragRef.current = {startX: event.clientX, startY: event.clientY, baseX: transform.x, baseY: transform.y};
            }}
            onPointerMove={event => {
                if (!dragRef.current) {
                    return;
                }
                const dx = event.clientX - dragRef.current.startX;
                const dy = event.clientY - dragRef.current.startY;
                setTransform(prev => ({...prev, x: dragRef.current!.baseX + dx, y: dragRef.current!.baseY + dy}));
            }}
            onPointerUp={() => {
                dragRef.current = null;
            }}
            onPointerCancel={() => {
                dragRef.current = null;
            }}
        >
            {failed ? (
                <div className="flex h-full flex-col items-center justify-center gap-2 text-white/75">
                    <ImageIcon className="h-10 w-10"/>
                    <p className="text-[13px]">图片加载失败，请检查文件是否可访问或使用下载</p>
                </div>
            ) : (
                <img
                    src={url}
                    alt={name || "预览图片"}
                    draggable={false}
                    onError={() => setFailed(true)}
                    className="pointer-events-none absolute left-1/2 top-1/2 max-h-full max-w-full object-contain transition-transform duration-75"
                    style={{
                        transform: `translate(calc(-50% + ${transform.x}px), calc(-50% + ${transform.y}px)) scale(${transform.scale}) rotate(${transform.rotation}deg)`,
                    }}
                />
            )}
            <div
                className="absolute bottom-3 left-1/2 flex -translate-x-1/2 items-center gap-0.5 rounded-full bg-black/70 px-1.5 py-1 text-white shadow-lg backdrop-blur"
                onPointerDown={event => event.stopPropagation()}
            >
                <ToolbarButton label="缩小" onClick={() => zoomBy(1 / 1.25)}>
                    <ZoomOutIcon className="h-4 w-4"/>
                </ToolbarButton>
                <button
                    type="button"
                    onClick={() => setTransform(prev => ({...prev, scale: 1, x: 0, y: 0}))}
                    className="min-w-[52px] rounded-full px-1.5 py-1 text-center text-[12px] tabular-nums text-white/90 hover:bg-white/15"
                    title="重置缩放（快捷键 0）"
                >
                    {Math.round(transform.scale * 100)}%
                </button>
                <ToolbarButton label="放大" onClick={() => zoomBy(1.25)}>
                    <ZoomInIcon className="h-4 w-4"/>
                </ToolbarButton>
                <span className="mx-1 h-4 w-px bg-white/20"/>
                <ToolbarButton label="旋转 90°" onClick={() => setTransform(prev => ({...prev, rotation: (prev.rotation + 90) % 360}))}>
                    <RotateCwIcon className="h-4 w-4"/>
                </ToolbarButton>
            </div>
        </div>
    );
}

function ToolbarButton({label, onClick, children}: {label: string; onClick: () => void; children: ReactNode}) {
    return (
        <button
            type="button"
            aria-label={label}
            title={label}
            onClick={onClick}
            className="flex h-8 w-8 items-center justify-center rounded-full text-white/90 transition-colors hover:bg-white/15"
        >
            {children}
        </button>
    );
}
