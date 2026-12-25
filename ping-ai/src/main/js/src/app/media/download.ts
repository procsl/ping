import {downloadUrlOf, type PreviewItem} from "./mediaTypes";

export async function downloadMedia(item: PreviewItem): Promise<void> {
    const targetUrl = item.downloadUrl || downloadUrlOf(item.url);
    const name = item.name || filenameFromUrl(item.url) || "file";
    try {
        const response = await fetch(targetUrl, {credentials: "same-origin"});
        if (!response.ok) {
            throw new Error(`HTTP ${response.status}`);
        }
        const blob = await response.blob();
        const objectUrl = URL.createObjectURL(blob);
        triggerAnchorDownload(objectUrl, name);
        window.setTimeout(() => URL.revokeObjectURL(objectUrl), 2000);
    } catch {
        triggerAnchorDownload(targetUrl, name);
    }
}

function triggerAnchorDownload(href: string, downloadName: string): void {
    const link = document.createElement("a");
    link.href = href;
    link.download = downloadName;
    link.rel = "noreferrer";
    link.style.display = "none";
    document.body.appendChild(link);
    link.click();
    link.remove();
}

function filenameFromUrl(url: string): string {
    const clean = url.split("?", 1)[0].split("#", 1)[0];
    const segment = clean.slice(clean.lastIndexOf("/") + 1);
    try {
        return decodeURIComponent(segment);
    } catch {
        return segment;
    }
}
