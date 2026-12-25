export const AVATAR_TONE_COUNT = 8;

const segmenter = typeof Intl !== "undefined" && "Segmenter" in Intl
    ? new Intl.Segmenter(undefined, {granularity: "grapheme"})
    : null;

export function avatarInitial(name: string | null | undefined): string {
    const value = (name ?? "").trim();
    if (!value) {
        return "A";
    }
    const first = segmenter
        ? segmenter.segment(value)[Symbol.iterator]().next().value?.segment
        : Array.from(value)[0];
    return (first ?? "A").toUpperCase();
}

export function avatarToneIndex(name: string | null | undefined): number {
    const value = (name ?? "agent").trim().toLowerCase() || "agent";
    let hash = 0;
    for (const char of value) {
        hash = (hash * 31 + (char.codePointAt(0) ?? 0)) >>> 0;
    }
    return hash % AVATAR_TONE_COUNT;
}

export function isImageAvatar(value: string): boolean {
    return /^(https?:\/\/|data:image\/|\/)/i.test(value);
}
