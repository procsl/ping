export type ToolMediaItem = {
    fileId: string;
    name: string;
    contentType: string;
    url: string;
};

const MEDIA_TAG_REGEX = /<media\s+([^>]*?)\/>/g;
const ATTR_REGEX = /([\w-]+)="([^"]*)"/g;

export function extractToolMedia(text: string): {cleanText: string; media: ToolMediaItem[]} {
    if (!text || !text.includes("<media ")) {
        return {cleanText: text ?? "", media: []};
    }
    const media: ToolMediaItem[] = [];
    MEDIA_TAG_REGEX.lastIndex = 0;
    const cleanText = text.replace(MEDIA_TAG_REGEX, (_full, attrBlock: string) => {
        const attrs: Record<string, string> = {};
        ATTR_REGEX.lastIndex = 0;
        for (const match of attrBlock.matchAll(ATTR_REGEX)) {
            attrs[match[1]] = decodeXmlAttr(match[2]);
        }
        if (attrs.file_id) {
            media.push({
                fileId: attrs.file_id,
                name: attrs.name || "媒体文件",
                contentType: attrs.content_type || "",
                url: attrs.url || `/v1/ai/files/${encodeURIComponent(attrs.file_id)}`,
            });
        }
        return "";
    }).replace(/\n{3,}/g, "\n\n").trim();
    return {cleanText, media};
}

function decodeXmlAttr(value: string): string {
    return value
        .replace(/&quot;/g, '"')
        .replace(/&lt;/g, "<")
        .replace(/&gt;/g, ">")
        .replace(/&amp;/g, "&");
}
