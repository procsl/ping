import {fileContentUrl, type FileAttachment} from "../sdk";
import {DownloadIcon, FileTextIcon} from "./icons";

type Props = {
    items?: FileAttachment[];
};

export default function MessageAttachments({items}: Props) {
    if (!items || items.length === 0) {
        return null;
    }

    return (
        <div className="flex flex-wrap justify-end gap-2">
            {items.map(item => {
                const url = fileContentUrl(item.id);
                if (item.contentType.startsWith("image/")) {
                    return (
                        <a
                            key={item.id}
                            href={url}
                            target="_blank"
                            rel="noreferrer"
                            title={`${item.name} · 点击查看原图`}
                            className="group overflow-hidden rounded-[12px] border border-[var(--border)] bg-[var(--bg-surface)] transition-shadow hover:shadow-md"
                        >
                            <img
                                src={url}
                                alt={item.name}
                                loading="lazy"
                                className="max-h-60 max-w-[240px] object-contain sm:max-w-[280px]"
                            />
                        </a>
                    );
                }
                if (item.contentType.startsWith("audio/")) {
                    return (
                        <div
                            key={item.id}
                            className="flex max-w-full flex-col gap-1.5 rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 py-2"
                        >
                            <span className="max-w-[240px] truncate text-[11px] text-[var(--fg-muted)]" title={item.name}>
                                {item.name}
                            </span>
                            <audio controls preload="metadata" src={url} className="h-8 w-60 max-w-full"/>
                        </div>
                    );
                }
                return (
                    <a
                        key={item.id}
                        href={fileContentUrl(item.id, true)}
                        download={item.name}
                        title="下载文件"
                        className="flex items-center gap-2.5 rounded-[10px] border border-[var(--border)] bg-[var(--bg-surface)] px-3 py-2.5 transition-colors hover:bg-[var(--fill-soft)]"
                    >
                        <FileTextIcon className="h-4 w-4 shrink-0 text-[var(--fg-muted)]"/>
                        <span className="min-w-0">
                            <span className="block max-w-[200px] truncate text-[12px] font-medium text-[var(--fg)]">
                                {item.name}
                            </span>
                            <span className="block text-[10px] text-[var(--fg-muted)]">
                                {formatFileSize(item.size)}
                            </span>
                        </span>
                        <DownloadIcon className="h-3.5 w-3.5 shrink-0 text-[var(--fg-muted)]"/>
                    </a>
                );
            })}
        </div>
    );
}

export function formatFileSize(size: number): string {
    if (!Number.isFinite(size) || size <= 0) {
        return "未知大小";
    }
    if (size < 1024) {
        return `${size} B`;
    }
    if (size < 1024 * 1024) {
        return `${(size / 1024).toFixed(size < 10 * 1024 ? 1 : 0)} KB`;
    }
    return `${(size / (1024 * 1024)).toFixed(1)} MB`;
}
