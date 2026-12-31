import {fileContentUrl, type FileAttachment} from "../sdk";
import {AudioIcon, DownloadIcon, FileTextIcon, ImageIcon, VideoIcon} from "./icons";
import {useMediaPreview} from "./media/MediaPreviewContext";
import {downloadMedia} from "./media/download";
import {mediaKindOf, type PreviewItem} from "./media/mediaTypes";

export {formatFileSize} from "./media/mediaTypes";
import {formatFileSize} from "./media/mediaTypes";

type Props = {
    items?: FileAttachment[];
};

export default function MessageAttachments({items}: Props) {
    const preview = useMediaPreview();
    if (!items || items.length === 0) {
        return null;
    }

    const gallery: PreviewItem[] = items
        .filter(item => mediaKindOf(item.contentType) === "image")
        .map(item => toPreviewItem(item));

    return (
        <div className="flex flex-wrap justify-end gap-2">
            {items.map(item => {
                const url = fileContentUrl(item.id);
                const kind = mediaKindOf(item.contentType, item.name);
                const previewItem = toPreviewItem(item, url);
                if (kind === "image") {
                    return (
                        <button
                            key={item.id}
                            type="button"
                            onClick={() => preview.open(previewItem, gallery)}
                            title={`${item.name} · 点击预览大图`}
                            className="group block overflow-hidden rounded-[12px] border border-[var(--border)] bg-[var(--bg-surface)] text-left transition-shadow hover:shadow-md"
                        >
                            <img
                                src={url}
                                alt={item.name}
                                loading="lazy"
                                className="max-h-60 max-w-[240px] object-contain sm:max-w-[280px]"
                            />
                        </button>
                    );
                }
                if (kind === "video") {
                    return (
                        <div
                            key={item.id}
                            className="group w-[240px] max-w-full overflow-hidden rounded-[12px] border border-[var(--border)] bg-[var(--bg-surface)] sm:w-[280px]"
                        >
                            <button
                                type="button"
                                onClick={() => preview.open(previewItem)}
                                title={`${item.name} · 点击播放视频`}
                                className="relative block h-36 w-full bg-black text-left"
                            >
                                <video
                                    src={url}
                                    preload="metadata"
                                    muted
                                    playsInline
                                    className="h-full w-full object-contain"
                                />
                                <span className="absolute inset-0 flex items-center justify-center bg-black/15 transition-colors group-hover:bg-black/25">
                                    <span className="flex h-11 w-11 items-center justify-center rounded-full bg-black/65 text-white backdrop-blur">
                                        <svg viewBox="0 0 24 24" className="ml-0.5 h-5 w-5 fill-current" aria-hidden="true">
                                            <path d="M7 4.5v15l12-7.5z"/>
                                        </svg>
                                    </span>
                                </span>
                            </button>
                            <div className="flex items-center justify-between gap-2 px-3 py-2">
                                <span className="min-w-0 truncate text-[12px] font-medium text-[var(--fg)]" title={item.name}>
                                    {item.name}
                                </span>
                                <DownloadButton item={previewItem}/>
                            </div>
                        </div>
                    );
                }
                if (kind === "audio") {
                    return (
                        <div
                            key={item.id}
                            className="flex w-[264px] max-w-full flex-col gap-1.5 rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 py-2.5"
                        >
                            <div className="flex items-center gap-1.5">
                                <AudioIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg-muted)]"/>
                                <button
                                    type="button"
                                    onClick={() => preview.open(previewItem)}
                                    title={`${item.name} · 打开音频预览器`}
                                    className="min-w-0 flex-1 truncate text-left text-[12px] font-medium text-[var(--fg)] hover:underline"
                                >
                                    {item.name}
                                </button>
                                <DownloadButton item={previewItem}/>
                            </div>
                            <audio controls preload="metadata" src={url} className="h-8 w-full max-w-full"/>
                        </div>
                    );
                }
                if (kind === "pdf") {
                    return (
                        <button
                            key={item.id}
                            type="button"
                            onClick={() => preview.open(previewItem)}
                            title={`${item.name} · 点击预览 PDF`}
                            className="flex max-w-full items-center gap-2.5 rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 py-2.5 text-left transition-colors hover:bg-[var(--fill-soft)]"
                        >
                            <FileTextIcon className="h-4 w-4 shrink-0 text-[var(--fg-muted)]"/>
                            <span className="min-w-0">
                                <span className="block max-w-[200px] truncate text-[12px] font-medium text-[var(--fg)]">
                                    {item.name}
                                </span>
                                <span className="block text-[10px] text-[var(--fg-muted)]">
                                    PDF · {formatFileSize(item.size)} · 点击预览
                                </span>
                            </span>
                        </button>
                    );
                }
                return (
                    <button
                        key={item.id}
                        type="button"
                        onClick={() => void downloadMedia(previewItem)}
                        title={`${item.name} · 下载文件`}
                        className="flex max-w-full items-center gap-2.5 rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 py-2.5 text-left transition-colors hover:bg-[var(--fill-soft)]"
                    >
                        <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-[6px] bg-[var(--fill-soft)] text-[10px] font-medium uppercase text-[var(--fg-muted)]">
                            {item.name.split(".").pop()?.slice(0, 4) || "FILE"}
                        </span>
                        <span className="min-w-0">
                            <span className="block max-w-[200px] truncate text-[12px] font-medium text-[var(--fg)]">
                                {item.name}
                            </span>
                            <span className="block text-[10px] text-[var(--fg-muted)]">
                                {formatFileSize(item.size)}
                            </span>
                        </span>
                        <DownloadIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg-muted)]"/>
                    </button>
                );
            })}
        </div>
    );
}

function DownloadButton({item}: {item: PreviewItem}) {
    return (
        <button
            type="button"
            aria-label={`下载 ${item.name || "文件"}`}
            title="下载文件"
            onClick={event => {
                event.stopPropagation();
                void downloadMedia(item);
            }}
            className="flex h-6 w-6 shrink-0 items-center justify-center rounded-[4px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
        >
            <DownloadIcon className="h-3.5 w-3.5"/>
        </button>
    );
}

function toPreviewItem(item: FileAttachment, url?: string): PreviewItem {
    const target = url ?? fileContentUrl(item.id);
    return {
        url: target,
        downloadUrl: fileContentUrl(item.id, true),
        name: item.name,
        contentType: item.contentType,
        size: item.size,
    };
}
