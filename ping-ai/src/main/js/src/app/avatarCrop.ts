import type { Area } from "react-easy-crop";

function loadImage(url: string): Promise<HTMLImageElement> {
    return new Promise((resolve, reject) => {
        const image = new Image();
        image.crossOrigin = "anonymous";
        image.onload = () => resolve(image);
        image.onerror = () => reject(new Error("图片加载失败，请更换图片重试"));
        image.src = url;
    });
}

function canvasToBlob(canvas: HTMLCanvasElement, type: string): Promise<Blob> {
    return new Promise((resolve, reject) => {
        canvas.toBlob(blob => {
            if (blob) {
                resolve(blob);
            } else {
                reject(new Error("图片编码失败"));
            }
        }, type);
    });
}

export async function getCroppedImageFile(
    imageSrc: string,
    pixelCrop: Area,
    rotation = 0,
    outputSize = 256,
): Promise<File> {
    const image = await loadImage(imageSrc);
    const radian = (rotation * Math.PI) / 180;
    const rotatedWidth = Math.abs(Math.cos(radian) * image.width)
        + Math.abs(Math.sin(radian) * image.height);
    const rotatedHeight = Math.abs(Math.sin(radian) * image.width)
        + Math.abs(Math.cos(radian) * image.height);

    const rotatedCanvas = document.createElement("canvas");
    rotatedCanvas.width = Math.max(1, Math.round(rotatedWidth));
    rotatedCanvas.height = Math.max(1, Math.round(rotatedHeight));
    const rotatedCtx = rotatedCanvas.getContext("2d");
    if (!rotatedCtx) {
        throw new Error("当前浏览器不支持图片处理");
    }
    rotatedCtx.translate(rotatedCanvas.width / 2, rotatedCanvas.height / 2);
    rotatedCtx.rotate(radian);
    rotatedCtx.drawImage(image, -image.width / 2, -image.height / 2);

    const targetCanvas = document.createElement("canvas");
    targetCanvas.width = outputSize;
    targetCanvas.height = outputSize;
    const targetCtx = targetCanvas.getContext("2d");
    if (!targetCtx) {
        throw new Error("当前浏览器不支持图片处理");
    }
    targetCtx.imageSmoothingQuality = "high";
    targetCtx.drawImage(
        rotatedCanvas,
        pixelCrop.x,
        pixelCrop.y,
        pixelCrop.width,
        pixelCrop.height,
        0,
        0,
        outputSize,
        outputSize,
    );

    const blob = await canvasToBlob(targetCanvas, "image/png");
    return new File([blob], "avatar.png", {type: "image/png"});
}
