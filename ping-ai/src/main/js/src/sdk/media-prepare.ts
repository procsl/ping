export const MEDIA_FILE_ACCEPT = [
    ".png", ".jpg", ".jpeg", ".webp", ".gif", ".bmp", ".svg",
    ".mp3", ".wav", ".m4a", ".ogg", ".oga", ".aac", ".flac",
    ".mp4", ".webm", ".mov", ".m4v", ".mkv",
    ".pdf",
    ".txt", ".md", ".markdown", ".json", ".jsonl", ".csv", ".log", ".xml", ".yaml", ".yml", ".toml",
    ".js", ".jsx", ".ts", ".tsx", ".java", ".py", ".go", ".rs", ".sh", ".sql", ".html", ".css",
    "image/png", "image/jpeg", "image/webp", "image/gif", "image/bmp", "image/svg+xml",
    "audio/*", "video/*", "application/pdf", "text/*",
].join(",");

export const MODEL_AUDIO_TARGET_RATE = 16000;
export const VIDEO_FRAME_COUNT = 6;

export function isNativeModelAudio(contentType: string, fileName = ""): boolean {
    const type = normalizeMime(contentType);
    if (type === "audio/mp3" || type === "audio/mpeg" || type === "audio/wav" || type === "audio/x-wav") {
        return true;
    }
    const ext = extensionOf(fileName);
    return type === "audio/webm" ? false : ext === "mp3" || ext === "wav";
}

export function needsAudioTranscode(contentType: string, fileName = ""): boolean {
    const type = normalizeMime(contentType);
    if (!type.startsWith("audio/")) {
        return false;
    }
    return !isNativeModelAudio(type, fileName);
}

export function isVideoMedia(contentType: string, fileName = ""): boolean {
    const type = normalizeMime(contentType);
    if (type.startsWith("video/")) {
        return true;
    }
    return ["mp4", "webm", "mov", "m4v", "mkv"].includes(extensionOf(fileName)) && !type.startsWith("audio/");
}

export function resampleToMono(channels: Float32Array[], sourceRate: number, targetRate = MODEL_AUDIO_TARGET_RATE): Float32Array {
    if (channels.length === 0 || sourceRate <= 0) {
        return new Float32Array(0);
    }
    const length = Math.max(...channels.map(item => item.length), 0);
    if (length === 0) {
        return new Float32Array(0);
    }
    const mono = new Float32Array(length);
    for (let i = 0; i < length; i += 1) {
        let sum = 0;
        let count = 0;
        for (const channel of channels) {
            if (i < channel.length) {
                sum += channel[i];
                count += 1;
            }
        }
        mono[i] = count > 0 ? sum / count : 0;
    }
    if (sourceRate === targetRate) {
        return mono;
    }
    const outLength = Math.max(1, Math.floor(length * targetRate / sourceRate));
    const out = new Float32Array(outLength);
    const ratio = sourceRate / targetRate;
    for (let i = 0; i < outLength; i += 1) {
        const pos = i * ratio;
        const left = Math.floor(pos);
        const right = Math.min(left + 1, mono.length - 1);
        const frac = pos - left;
        out[i] = mono[Math.min(left, mono.length - 1)] * (1 - frac) + mono[right] * frac;
    }
    return out;
}

export function encodeMonoWavPcm16(samples: Float32Array, sampleRate: number): ArrayBuffer {
    const dataBytes = samples.length * 2;
    const buffer = new ArrayBuffer(44 + dataBytes);
    const view = new DataView(buffer);
    writeAscii(view, 0, "RIFF");
    view.setUint32(4, 36 + dataBytes, true);
    writeAscii(view, 8, "WAVE");
    writeAscii(view, 12, "fmt ");
    view.setUint32(16, 16, true);
    view.setUint16(20, 1, true);
    view.setUint16(22, 1, true);
    view.setUint32(24, sampleRate, true);
    view.setUint32(28, sampleRate * 2, true);
    view.setUint16(32, 2, true);
    view.setUint16(34, 16, true);
    writeAscii(view, 36, "data");
    view.setUint32(40, dataBytes, true);
    for (let i = 0; i < samples.length; i += 1) {
        const clamped = Math.max(-1, Math.min(1, samples[i]));
        view.setInt16(44 + i * 2, clamped < 0 ? Math.round(clamped * 0x8000) : Math.round(clamped * 0x7fff), true);
    }
    return buffer;
}

export async function transcodeAudioToWavFile(file: File): Promise<File> {
    const AudioCtx = window.AudioContext ?? (window as unknown as {webkitAudioContext?: typeof AudioContext}).webkitAudioContext;
    if (!AudioCtx) {
        throw new Error("当前浏览器不支持音频解码");
    }
    const ctx = new AudioCtx();
    try {
        const buffer = await ctx.decodeAudioData(await file.arrayBuffer());
        const mono = resampleToMono(Array.from({length: buffer.numberOfChannels}, (_, i) => buffer.getChannelData(i)), buffer.sampleRate);
        if (mono.length === 0) {
            throw new Error("音频内容为空");
        }
        const wav = encodeMonoWavPcm16(mono, MODEL_AUDIO_TARGET_RATE);
        const base = file.name.replace(/\.[^.]+$/, "") || "audio";
        return new File([wav], `${base}.wav`, {type: "audio/wav"});
    } finally {
        await ctx.close().catch(() => undefined);
    }
}

export async function extractVideoFrameFiles(file: File, count = VIDEO_FRAME_COUNT): Promise<File[]> {
    const url = URL.createObjectURL(file);
    const video = document.createElement("video");
    video.muted = true;
    video.playsInline = true;
    video.preload = "auto";
    video.src = url;
    try {
        await waitForEvent(video, "loadedmetadata", 12000);
        const duration = Number.isFinite(video.duration) && video.duration > 0 ? video.duration : 1;
        const base = file.name.replace(/\.[^.]+$/, "") || "video";
        const results: File[] = [];
        for (let i = 0; i < count; i += 1) {
            const target = Math.min(Math.max(0, duration - 0.05), duration * (i + 0.5) / count);
            try {
                await seekVideo(video, target);
                const maxSide = 1280;
                const vw = video.videoWidth || 640;
                const vh = video.videoHeight || 360;
                const scale = Math.min(1, maxSide / Math.max(vw, vh));
                const canvas = document.createElement("canvas");
                canvas.width = Math.max(1, Math.round(vw * scale));
                canvas.height = Math.max(1, Math.round(vh * scale));
                const ctx = canvas.getContext("2d");
                if (!ctx) {
                    continue;
                }
                ctx.drawImage(video, 0, 0, canvas.width, canvas.height);
                const blob = await new Promise<Blob | null>(resolve => canvas.toBlob(resolve, "image/jpeg", 0.85));
                if (blob) {
                    results.push(new File([blob], `${base}-frame-${i + 1}.jpg`, {type: "image/jpeg"}));
                }
            } catch {
                continue;
            }
        }
        return results;
    } finally {
        video.pause();
        video.removeAttribute("src");
        video.load();
        URL.revokeObjectURL(url);
    }
}

async function seekVideo(video: HTMLVideoElement, time: number): Promise<void> {
    if (Math.abs(video.currentTime - time) < 0.02 && video.readyState >= 2) {
        return;
    }
    video.currentTime = time;
    await waitForEvent(video, "seeked", 6000);
}

function waitForEvent(target: EventTarget, eventName: string, timeoutMs: number): Promise<void> {
    return new Promise((resolve, reject) => {
        const timer = window.setTimeout(() => {
            cleanup();
            reject(new Error(`等待媒体 ${eventName} 超时`));
        }, timeoutMs);
        const onDone = () => {
            cleanup();
            resolve();
        };
        const onError = () => {
            cleanup();
            reject(new Error(`媒体事件 ${eventName} 失败`));
        };
        const cleanup = () => {
            window.clearTimeout(timer);
            target.removeEventListener(eventName, onDone);
            target.removeEventListener("error", onError);
        };
        target.addEventListener(eventName, onDone, {once: true});
        target.addEventListener("error", onError, {once: true});
    });
}

function writeAscii(view: DataView, offset: number, value: string): void {
    for (let i = 0; i < value.length; i += 1) {
        view.setUint8(offset + i, value.charCodeAt(i));
    }
}

function normalizeMime(contentType: string): string {
    return (contentType || "").split(";", 1)[0].trim().toLowerCase();
}

function extensionOf(fileName: string): string {
    const idx = fileName.lastIndexOf(".");
    return idx < 0 ? "" : fileName.slice(idx + 1).toLowerCase();
}
