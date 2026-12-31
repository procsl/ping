export type MediaKind = "image" | "video" | "audio" | "pdf" | "other";

export type PreviewItem = {
    url: string;
    name?: string;
    contentType?: string;
    size?: number;
    downloadUrl?: string;
};

const IMAGE_EXT = new Set(["png", "jpg", "jpeg", "gif", "webp", "bmp", "avif", "svg", "ico"]);
const VIDEO_EXT = new Set(["mp4", "webm", "mov", "m4v", "mkv"]);
const AUDIO_EXT = new Set(["mp3", "wav", "m4a", "ogg", "oga", "flac", "aac", "opus"]);

export function mediaKindOf(contentType?: string | null, urlOrName?: string | null): MediaKind {
    const type = (contentType ?? "").split(";", 1)[0].trim().toLowerCase();
    if (type.startsWith("image/")) {
        return "image";
    }
    if (type.startsWith("video/")) {
        return "video";
    }
    if (type.startsWith("audio/")) {
        return "audio";
    }
    if (type === "application/pdf") {
        return "pdf";
    }
    const ext = extensionOf(urlOrName ?? "");
    if (AUDIO_EXT.has(ext)) {
        return "audio";
    }
    if (VIDEO_EXT.has(ext)) {
        return "video";
    }
    if (IMAGE_EXT.has(ext)) {
        return "image";
    }
    if (ext === "pdf") {
        return "pdf";
    }
    return "other";
}

export function fileIdFromUrl(url?: string | null): string | null {
    if (!url) {
        return null;
    }
    const match = /\/v1\/ai\/files\/([^/?#]+)/.exec(url);
    return match ? decodeURIComponent(match[1]) : null;
}

export function downloadUrlOf(url: string): string {
    if (!fileIdFromUrl(url) || url.includes("download=")) {
        return url;
    }
    return `${url}${url.includes("?") ? "&" : "?"}download=true`;
}

export function isPreviewableMediaUrl(href?: string | null): boolean {
    if (!href || !href.trim()) {
        return false;
    }
    const trimmed = href.trim();
    if (trimmed.startsWith("#") || /^(mailto|tel|javascript):/i.test(trimmed)) {
        return false;
    }
    if (fileIdFromUrl(trimmed) || trimmed.startsWith("data:image/") || trimmed.startsWith("blob:")) {
        return true;
    }
    return mediaKindOf(null, trimmed) !== "other";
}

export function isInternalFileUrl(url: string): boolean {
    return fileIdFromUrl(url) !== null;
}

function extensionOf(raw: string): string {
    const clean = raw.split("?", 1)[0].split("#", 1)[0];
    const segment = clean.slice(clean.lastIndexOf("/") + 1);
    const dot = segment.lastIndexOf(".");
    return dot < 0 ? "" : segment.slice(dot + 1).toLowerCase();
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
