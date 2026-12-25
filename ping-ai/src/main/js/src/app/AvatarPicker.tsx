import { useCallback, useEffect, useRef, useState } from "react";
import Cropper, { type Area } from "react-easy-crop";
import "react-easy-crop/react-easy-crop.css";
import type { FileApi } from "../sdk";
import AgentAvatar from "./AgentAvatar";
import { ImageIcon, UploadIcon } from "./icons";
import { getCroppedImageFile } from "./avatarCrop";
import { Button, Dialog } from "./ui";

type Props = {
    name: string;
    avatar: string;
    fileApi: FileApi;
    onChange: (next: string) => void;
};

export default function AvatarPicker({ name, avatar, fileApi, onChange }: Props) {
    const fileInputRef = useRef<HTMLInputElement>(null);
    const [imageSrc, setImageSrc] = useState<string | null>(null);
    const [crop, setCrop] = useState({ x: 0, y: 0 });
    const [zoom, setZoom] = useState(1);
    const [rotation, setRotation] = useState(0);
    const [croppedAreaPixels, setCroppedAreaPixels] = useState<Area | null>(null);
    const [uploading, setUploading] = useState(false);
    const [error, setError] = useState("");

    const closeCrop = useCallback(() => {
        if (uploading) {
            return;
        }
        setImageSrc(null);
        setCrop({ x: 0, y: 0 });
        setZoom(1);
        setRotation(0);
        setCroppedAreaPixels(null);
        setError("");
    }, [uploading]);

    useEffect(() => () => {
        if (imageSrc) {
            URL.revokeObjectURL(imageSrc);
        }
    }, [imageSrc]);

    const onFileSelected = (event: React.ChangeEvent<HTMLInputElement>) => {
        const file = event.target.files?.[0];
        event.target.value = "";
        setError("");
        if (!file) {
            return;
        }
        if (!file.type.startsWith("image/")) {
            setError("请选择图片文件（PNG、JPG、WebP 等）");
            return;
        }
        if (file.size > 15 * 1024 * 1024) {
            setError("图片不能超过 15MB");
            return;
        }
        setImageSrc(URL.createObjectURL(file));
        setCrop({ x: 0, y: 0 });
        setZoom(1);
        setRotation(0);
        setCroppedAreaPixels(null);
    };

    const onCropComplete = useCallback((_area: Area, pixels: Area) => {
        setCroppedAreaPixels(pixels);
    }, []);

    const confirmUpload = async () => {
        if (!imageSrc || !croppedAreaPixels || uploading) {
            return;
        }
        setUploading(true);
        setError("");
        try {
            const croppedFile = await getCroppedImageFile(imageSrc, croppedAreaPixels, rotation, 256);
            const uploaded = await fileApi.upload(croppedFile);
            onChange(fileApi.url(uploaded.id));
            setImageSrc(null);
            setCrop({ x: 0, y: 0 });
            setZoom(1);
            setRotation(0);
            setCroppedAreaPixels(null);
        } catch (cause) {
            setError(cause instanceof Error ? cause.message : String(cause));
        } finally {
            setUploading(false);
        }
    };

    return (
        <div className="flex flex-wrap items-center gap-3">
            <span className="flex h-14 w-14 shrink-0 items-center justify-center overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)]">
                <AgentAvatar agent={{ name, avatar }} />
            </span>
            <div className="min-w-0 flex-1">
                <div className="flex flex-wrap items-center gap-2">
                    <Button
                        type="button"
                        variant="secondary"
                        size="sm"
                        onClick={() => fileInputRef.current?.click()}
                    >
                        <UploadIcon className="h-3.5 w-3.5" />
                        {avatar ? "更换图片" : "上传图片"}
                    </Button>
                    {avatar && (
                        <Button
                            type="button"
                            variant="ghost"
                            size="sm"
                            onClick={() => onChange("")}
                        >
                            清除头像
                        </Button>
                    )}
                    <input
                        ref={fileInputRef}
                        type="file"
                        accept="image/png,image/jpeg,image/webp,image/gif"
                        className="hidden"
                        onChange={onFileSelected}
                    />
                </div>
                <div className="mt-1.5 text-[11px] leading-4 text-[var(--fg-muted)]">
                    不上传时按 Agent 名称生成文字头像。
                </div>
                {error && !imageSrc && (
                    <div className="mt-1.5 text-[11px] leading-4 text-[var(--danger-fg)]">{error}</div>
                )}
            </div>

            <Dialog
                open={imageSrc !== null}
                title="剪裁头像"
                subtitle="拖动选择区域，滚轮或滑块缩放"
                icon={<ImageIcon className="h-4 w-4" />}
                ariaLabel="剪裁头像"
                maxWidthClass="max-w-[440px]"
                busy={uploading}
                onClose={closeCrop}
                footer={(
                    <>
                        <Button variant="secondary" onClick={closeCrop} disabled={uploading}>
                            取消
                        </Button>
                        <Button
                            variant="primary"
                            onClick={() => void confirmUpload()}
                            disabled={uploading || !croppedAreaPixels}
                        >
                            {uploading ? "上传中..." : "上传并使用"}
                        </Button>
                    </>
                )}
            >
                <div className="space-y-3">
                    {error && (
                        <div className="rounded-[8px] border border-[var(--danger-border)] bg-[var(--danger-bg)] px-3 py-2 text-[12px] text-[var(--danger-fg)]">
                            {error}
                        </div>
                    )}
                    {imageSrc && (
                        <div className="relative h-64 w-full overflow-hidden rounded-[10px] border border-[var(--border)] bg-[var(--bg-deep)] sm:h-72">
                            <Cropper
                                image={imageSrc}
                                crop={crop}
                                zoom={zoom}
                                rotation={rotation}
                                aspect={1}
                                minZoom={1}
                                maxZoom={3}
                                cropShape="rect"
                                showGrid
                                roundCropAreaPixels
                                onCropChange={setCrop}
                                onZoomChange={setZoom}
                                onRotationChange={setRotation}
                                onCropComplete={onCropComplete}
                            />
                        </div>
                    )}
                    <div className="flex items-center gap-3">
                        <span className="shrink-0 text-[11px] text-[var(--fg-muted)]">缩放</span>
                        <input
                            type="range"
                            min={1}
                            max={3}
                            step={0.05}
                            value={zoom}
                            aria-label="头像缩放比例"
                            onChange={event => setZoom(Number(event.target.value))}
                            className="h-1.5 min-w-0 flex-1 cursor-pointer accent-[var(--contrast-bg)]"
                        />
                        <Button
                            type="button"
                            variant="secondary"
                            size="sm"
                            onClick={() => setRotation(value => (value + 90) % 360)}
                        >
                            旋转 90°
                        </Button>
                    </div>
                </div>
            </Dialog>
        </div>
    );
}
