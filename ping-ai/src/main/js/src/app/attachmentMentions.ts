import type { Unstable_DirectiveFormatter, Unstable_DirectiveSegment } from "@assistant-ui/core";

export const ATTACHMENT_DIRECTIVE_TYPE = "attachment";
const LABEL_PATTERN = "pasted-[a-z0-9-]+\\.[a-z0-9]+";

export function isInlineAttachmentLabel(name: string): boolean {
    return new RegExp(`^${LABEL_PATTERN}$`, "i").test(name);
}

export function displayAttachmentMention(label: string): string {
    return label.startsWith("@") ? label : `@${label}`;
}

export const attachmentFormatter: Unstable_DirectiveFormatter = {
    serialize(item) {
        const label = item.label.startsWith("@") ? item.label.slice(1) : item.label;
        return `@${label}`;
    },
    parse(text): Unstable_DirectiveSegment[] {
        const segments: Unstable_DirectiveSegment[] = [];
        const regex = new RegExp(`(@(${LABEL_PATTERN}))(?![\\w.])`, "gi");
        let lastIndex = 0;
        for (const match of text.matchAll(regex)) {
            const index = match.index ?? 0;
            if (index > lastIndex) {
                segments.push({kind: "text", text: text.slice(lastIndex, index)});
            }
            const label = match[2].toLowerCase();
            segments.push({
                kind: "mention",
                type: ATTACHMENT_DIRECTIVE_TYPE,
                id: label,
                label,
            });
            lastIndex = index + match[0].length;
        }
        if (lastIndex < text.length) {
            segments.push({kind: "text", text: text.slice(lastIndex)});
        }
        return segments.length > 0 ? segments : [{kind: "text", text}];
    },
};

export function allocatePastedLabel(file: File, startSeq: number, used: Set<string>): {label: string; nextSeq: number} {
    const ext = extensionOf(file);
    const prefix = file.type.toLowerCase().startsWith("image/") ? "pasted-image" : "pasted-file";
    let seq = Math.max(1, startSeq);
    let candidate = `${prefix}-${seq}.${ext}`;
    while (used.has(candidate)) {
        seq += 1;
        candidate = `${prefix}-${seq}.${ext}`;
    }
    used.add(candidate);
    return {label: candidate, nextSeq: seq + 1};
}

function extensionOf(file: File): string {
    const type = file.type.toLowerCase();
    if (type === "image/png") return "png";
    if (type === "image/jpeg") return "jpg";
    if (type === "image/webp") return "webp";
    if (type === "image/gif") return "gif";
    if (type === "application/pdf") return "pdf";
    const dot = file.name.lastIndexOf(".");
    if (dot >= 0) {
        const suffix = file.name.slice(dot + 1).toLowerCase().replace(/[^a-z0-9]/g, "");
        if (suffix) {
            return suffix;
        }
    }
    return file.type.startsWith("image/") ? "png" : "bin";
}
