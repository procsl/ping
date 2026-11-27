/**
 * 输入区媒体附件（Q53/Q55）：选完立即上传、缩略图预览、失败红点重试、可移除。
 * 上传状态由 mediaUploader 单例管理（只存内存，Q44）。
 * 本组件始终渲染隐藏 file input，供 Composer 的「＋」按钮触发（data-ai-file-input）。
 */

import {useSyncExternalStore, useRef} from 'react';
import {mediaUploader} from '../transport/mediaUploader';

type Props = Record<string, never>;

export default function ComposerMedia(_props: Props) {
    const items = useSyncExternalStore(
        mediaUploader.subscribe.bind(mediaUploader),
        mediaUploader.getSnapshot.bind(mediaUploader),
    );
    const fileRef = useRef<HTMLInputElement>(null);

    const onFiles = (files: FileList | null) => {
        if (files && files.length > 0) mediaUploader.add(files);
        if (fileRef.current) fileRef.current.value = '';
    };

    return (
        <>
            {items.length > 0 && (
                <div className="flex flex-wrap gap-2 px-3 pb-2">
                    {items.map(item => (
                        <div key={item.localId} className="relative">
                            {item.kind === 'image' && item.previewUrl ? (
                                <img
                                    src={item.previewUrl}
                                    alt={item.name}
                                    className="h-16 w-16 rounded-md border border-slate-200 object-cover"
                                />
                            ) : (
                                <div className="flex h-16 w-28 items-center justify-center rounded-md border border-slate-200 bg-slate-50 px-2 text-xs text-slate-500">
                                    <span className="truncate">{item.name}</span>
                                </div>
                            )}

                            {/* 上传中遮罩 */}
                            {item.status === 'uploading' && (
                                <div className="absolute inset-0 flex items-center justify-center rounded-md bg-black/40">
                                    <span className="inline-block animate-spin text-sm text-white">⟳</span>
                                </div>
                            )}

                            {/* 失败：红点 + 点击重试（Q55） */}
                            {item.status === 'error' && (
                                <button
                                    type="button"
                                    className="absolute inset-0 flex flex-col items-center justify-center rounded-md bg-red-500/80 text-xs text-white"
                                    title={`${item.error ?? '上传失败'}，点击重试`}
                                    onClick={() => mediaUploader.retry(item.localId)}
                                >
                                    <span className="text-base">⚠</span>
                                    <span>重试</span>
                                </button>
                            )}

                            {/* 移除 */}
                            <button
                                type="button"
                                aria-label={`移除 ${item.name}`}
                                className="absolute -right-1.5 -top-1.5 flex h-5 w-5 items-center justify-center rounded-full bg-slate-700 text-xs text-white hover:bg-slate-900"
                                onClick={() => mediaUploader.remove(item.localId)}
                            >
                                ✕
                            </button>
                        </div>
                    ))}
                </div>
            )}

            <input
                ref={fileRef}
                data-ai-file-input=""
                type="file"
                multiple
                accept="image/*,audio/*"
                className="hidden"
                onChange={e => onFiles(e.target.files)}
            />
        </>
    );
}
