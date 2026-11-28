/**
 * 媒体上传（约定 5：选完立即上传，POST /v1/ai/media 拿 token；
 * media 必须是完整 token 才可发送）。状态只存内存（Q40/Q44）。
 */

import type {MediaRef} from './wsChannel';

/** 单个上传项的生命周期 */
export type UploadItem = {
    /** 本地唯一 id（React key） */
    localId: string;
    file: File;
    /** image / audio，与后端限制一致（image/*、audio/*，约定 8） */
    kind: 'image' | 'audio';
    status: 'uploading' | 'done' | 'error';
    /** 上传成功后的线上 token（带原始后缀） */
    token?: string;
    mimeType: string;
    name: string;
    /** 本地预览 URL（图片缩略图用，仅内存） */
    previewUrl?: string;
    error?: string;
};

const MAX_SIZE = 20 * 1024 * 1024;   // 默认 20MB，与后端 properties 默认一致（约定 8）

type Listener = () => void;

class MediaUploader {
    private items: UploadItem[] = [];
    private listeners = new Set<Listener>();
    private seq = 0;

    subscribe(listener: Listener): () => void {
        this.listeners.add(listener);
        return () => this.listeners.delete(listener);
    }

    getSnapshot(): UploadItem[] {
        return this.items;
    }

    /**
     * 选择文件后立即上传（Q53）。类型/大小不合规直接标 error 不发请求。
     * 多选一次可传多个（Q53）。
     */
    add(files: FileList | File[]): void {
        for (const file of Array.from(files)) {
            const isImage = file.type.startsWith('image/');
            const isAudio = file.type.startsWith('audio/');
            const item: UploadItem = {
                localId: `up-${++this.seq}`,
                file,
                kind: isImage ? 'image' : 'audio',
                status: 'uploading',
                mimeType: file.type || 'application/octet-stream',
                name: file.name,
                previewUrl: isImage ? URL.createObjectURL(file) : undefined,
            };
            if (!isImage && !isAudio) {
                item.status = 'error';
                item.error = '仅支持图片或音频';
            } else if (file.size > MAX_SIZE) {
                item.status = 'error';
                item.error = '超过 20MB 限制';
            }
            this.items = [...this.items, item];
            this.notify();
            if (item.status === 'uploading') void this.upload(item.localId);
        }
    }

    /** 失败重试（Q55：缩略图红点 + 点击重试） */
    retry(localId: string): void {
        const idx = this.items.findIndex(i => i.localId === localId);
        if (idx < 0) return;
        const item = this.items[idx];
        if (item.status !== 'error') return;
        this.items = this.items.map((i, j) => j === idx
            ? {...i, status: 'uploading', error: undefined} : i);
        this.notify();
        void this.upload(localId);
    }

    remove(localId: string): void {
        const item = this.items.find(i => i.localId === localId);
        if (item?.previewUrl) URL.revokeObjectURL(item.previewUrl);
        this.items = this.items.filter(i => i.localId !== localId);
        this.notify();
    }

    /** 清空（发送成功或切换会话后调用） */
    clear(): void {
        for (const i of this.items) {
            if (i.previewUrl) URL.revokeObjectURL(i.previewUrl);
        }
        this.items = [];
        this.notify();
    }

    /** 是否存在未完成的上传（发送前检查，Q58②） */
    hasPending(): boolean {
        return this.items.some(i => i.status === 'uploading');
    }

    /** 是否存在失败项（有则不允许发送，需重试或移除） */
    hasError(): boolean {
        return this.items.some(i => i.status === 'error');
    }

    /** 已完成项转线上 media 数组（chat.media） */
    toMediaRefs(): MediaRef[] {
        return this.items
            .filter(i => i.status === 'done' && i.token)
            .map(i => ({
                type: i.kind,
                mime_type: i.mimeType,
                url: i.token!,
                name: i.name,
            }));
    }

    private async upload(localId: string): Promise<void> {
        const item = this.items.find(i => i.localId === localId);
        if (!item) return;
        const form = new FormData();
        form.append('file', item.file);          // 字段名 file（Q59 决定 6）
        try {
            const resp = await fetch('/v1/ai/media', {method: 'POST', body: form});
            if (!resp.ok) throw new Error(`上传失败（${resp.status}）`);
            const data = await resp.json() as { url: string; mime_type: string; name: string };
            this.patch(localId, {status: 'done', token: data.url});
        } catch (e) {
            this.patch(localId, {
                status: 'error',
                error: e instanceof Error ? e.message : '上传失败',
            });
        }
    }

    private patch(localId: string, patch: Partial<UploadItem>): void {
        this.items = this.items.map(i => i.localId === localId ? {...i, ...patch} : i);
        this.notify();
    }

    private notify(): void {
        for (const l of this.listeners) l();
    }
}

/** 页面级单例：前端数据只存内存（Q44） */
export const mediaUploader = new MediaUploader();
