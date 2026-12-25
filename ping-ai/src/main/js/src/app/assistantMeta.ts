export function formatDurationZh(durationMs: number | undefined): string | null {
    if (durationMs === undefined || !Number.isFinite(durationMs) || durationMs < 0) {
        return null;
    }
    const totalSeconds = Math.max(0, Math.round(durationMs / 1000));
    if (totalSeconds < 60) {
        return `${totalSeconds} 秒`;
    }
    if (totalSeconds < 3600) {
        const minutes = Math.floor(totalSeconds / 60);
        const seconds = totalSeconds % 60;
        return `${minutes} 分钟 ${seconds} 秒`;
    }
    const hours = Math.floor(totalSeconds / 3600);
    const minutes = Math.floor((totalSeconds % 3600) / 60);
    return `${hours} 小时 ${minutes} 分钟`;
}

export function buildAssistantFooterMeta(
    modelLabel: string | null | undefined,
    durationMs: number | undefined,
): string {
    const label = (modelLabel ?? "").trim();
    const duration = formatDurationZh(durationMs) ?? "";
    return [label, duration].filter(Boolean).join(" · ");
}
