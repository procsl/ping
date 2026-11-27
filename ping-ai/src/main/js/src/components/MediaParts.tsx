/**
 * 媒体部件渲染（Q52）：图片缩略图（点击大图）+ 音频播放器。
 * url 已是加密 token（Q36.1），直接指向下载接口。
 */

import {useState} from 'react';
import type {MediaPart} from '../transport/aiTransport';

type Props = {
    media: MediaPart[];
};

export default function MediaParts({media}: Props) {
    const [lightbox, setLightbox] = useState<string | null>(null);

    if (media.length === 0) return null;

    return (
        <>
            <div className="mt-1 flex flex-wrap gap-2">
                {media.map((m, i) => m.kind === 'image' ? (
                    <button
                        key={i}
                        type="button"
                        className="block overflow-hidden rounded-md border border-slate-200"
                        onClick={() => setLightbox(m.url)}
                        title={m.name}
                    >
                        <img
                            src={mediaUrl(m.url)}
                            alt={m.name ?? '图片'}
                            loading="lazy"
                            className="h-24 w-24 object-cover"
                        />
                    </button>
                ) : (
                    <audio
                        key={i}
                        controls
                        preload="metadata"
                        src={mediaUrl(m.url)}
                        className="h-9 max-w-[16rem]"
                    />
                ))}
            </div>

            {lightbox && (
                <div
                    className="fixed inset-0 z-50 flex cursor-zoom-out items-center justify-center bg-black/80 p-4"
                    onClick={() => setLightbox(null)}
                    role="presentation"
                >
                    <img
                        src={mediaUrl(lightbox)}
                        alt="大图预览"
                        className="max-h-full max-w-full rounded-lg object-contain"
                    />
                </div>
            )}
        </>
    );
}

/** token → 下载地址（{token}.{suffix} 形态直接拼接） */
function mediaUrl(token: string): string {
    return `/v1/ai/media/${token}`;
}
