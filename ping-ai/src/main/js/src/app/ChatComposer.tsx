import {useEffect, useState, useSyncExternalStore} from "react";
import {
    ComposerPrimitive,
    useAui,
    useAuiState,
} from "@assistant-ui/react";
import type {Attachment} from "@assistant-ui/react";
import type {ModelConfigView, ProviderCatalogGroup, SessionManager} from "../sdk";
import {ArrowUpIcon, CloseIcon, PlusIcon, StopIcon} from "./icons";
import {formatFileSize} from "./MessageAttachments";
import ModelPicker from "./ModelPicker";

type Props = {
    sdk: SessionManager;
    agentName: string;
    models: ModelConfigView[];
    defaultModelId: number | null;
    modelId: number | null;
    modelName: string | null;
    onModelChange: (modelId: number | null, modelName: string | null) => void;
    fetchCatalog: (refresh?: boolean) => Promise<ProviderCatalogGroup[]>;
    reasoningEffort: string;
    onReasoningChange: (effort: string) => void;
};

const MOBILE_QUERY = "(max-width: 767px)";

function useIsMobile(): boolean {
    return useSyncExternalStore(
        onChange => {
            const media = window.matchMedia(MOBILE_QUERY);
            media.addEventListener("change", onChange);
            return () => media.removeEventListener("change", onChange);
        },
        () => window.matchMedia(MOBILE_QUERY).matches,
        () => false,
    );
}

export default function ChatComposer({
    sdk,
    agentName,
    models,
    defaultModelId,
    modelId,
    modelName,
    onModelChange,
    fetchCatalog,
    reasoningEffort,
    onReasoningChange,
}: Props) {
    const running = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().running,
    );
    const mobile = useIsMobile();
    const aui = useAui();
    const attachments = useAuiState(s => s.composer.attachments);
    const [dragging, setDragging] = useState(false);

    const addFiles = (files: FileList | File[]) => {
        for (const file of Array.from(files)) {
            void aui.composer.addAttachment(file);
        }
    };


    return (
        <div className="relative shrink-0 px-4 pb-[calc(env(safe-area-inset-bottom)+14px)] pt-3 sm:px-6 md:pb-5 md:pt-1">
            <div className="mx-auto w-full max-w-[720px]">
                <ComposerPrimitive.Root
                    onDragOver={event => {
                        event.preventDefault();
                        if (event.dataTransfer.types.includes("Files")) {
                            setDragging(true);
                        }
                    }}
                    onDragLeave={event => {
                        if (event.currentTarget === event.target) {
                            setDragging(false);
                        }
                    }}
                    onDrop={event => {
                        event.preventDefault();
                        setDragging(false);
                        if (event.dataTransfer.files.length > 0) {
                            addFiles(event.dataTransfer.files);
                        }
                    }}
                    onPaste={event => {
                        const files = event.clipboardData?.files;
                        if (files && files.length > 0) {
                            event.preventDefault();
                            addFiles(files);
                        }
                    }}
                    className={`flex flex-col rounded-[18px] border px-4 pb-2 pt-3.5 shadow-[var(--card-shadow)] transition-colors duration-150 ${
                        dragging
                            ? "border-[var(--fg)] bg-[var(--fill-soft)]"
                            : "border-[var(--border)] bg-[var(--bg-surface)] focus-within:border-[var(--ring)]"
                    }`}
                >
                    {attachments.length > 0 && (
                        <div className="mb-2.5 flex flex-wrap gap-2">
                            <ComposerPrimitive.Attachments>
                                {({attachment}) => (
                                    <DraftAttachmentChip
                                        key={attachment.id}
                                        attachment={attachment}
                                        onRemove={() => {
                                            void aui.composer.attachment({id: attachment.id}).remove();
                                        }}
                                    />
                                )}
                            </ComposerPrimitive.Attachments>
                        </div>
                    )}
                    <ComposerPrimitive.Input
                        className="max-h-60 min-h-[52px] w-full resize-none bg-transparent text-[15px] leading-[24px] text-[var(--fg)] outline-none placeholder:text-[var(--fg-muted)] sm:text-[14px] sm:leading-[22px]"
                        minRows={mobile ? 1 : 2}
                        maxRows={10}
                        submitOnEnter={!mobile}
                        cancelOnEscape
                        enterKeyHint={mobile ? "enter" : "send"}
                        autoComplete="off"
                        placeholder={dragging ? "松开即可添加文件..." : "给 Agent 发消息..."}
                    />
                    <div className="mt-1 flex flex-wrap items-center gap-1 sm:gap-2">
                        <ModelPicker
                            fetchCatalog={fetchCatalog}
                            models={models}
                            defaultModelId={defaultModelId}
                            modelId={modelId}
                            modelName={modelName}
                            onModelChange={onModelChange}
                            reasoningEffort={reasoningEffort}
                            onReasoningChange={onReasoningChange}
                        />
                    </div>
                </ComposerPrimitive.Root>

                <div className="mt-2.5 flex items-center justify-between gap-3 px-1">
                    <div className="flex min-w-0 items-center gap-2.5">
                        <ComposerPrimitive.AddAttachment
                            multiple
                            className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full text-[var(--fg)] transition-colors hover:bg-[var(--fill-soft)] active:scale-95 sm:h-9 sm:w-9"
                            aria-label="上传文件"
                            title="上传图片、MP3/WAV 音频或 PDF（也可直接粘贴或拖入）"
                        >
                            <PlusIcon className="h-5 w-5"/>
                        </ComposerPrimitive.AddAttachment>
                        <span className="truncate text-[11px] text-[var(--fg-muted)]">
                            {agentName} · 支持图片 / 音频 / PDF
                        </span>
                    </div>
                    <div className="flex shrink-0 items-center gap-2">
                        {!running && (
                            <ComposerPrimitive.Resume className="inline-flex h-10 items-center justify-center rounded-full border border-[var(--border)] bg-[var(--bg-surface)] px-4 text-[12px] font-medium text-[var(--fg)] transition-colors hover:bg-[var(--fill-soft)] active:scale-95 sm:h-9">
                                恢复回复
                            </ComposerPrimitive.Resume>
                        )}
                        {running ? (
                            <ComposerPrimitive.Cancel
                                className="inline-flex h-11 items-center justify-center gap-1.5 rounded-full bg-[var(--contrast-bg)] px-5 text-[13px] font-medium text-[var(--contrast-fg)] shadow-sm transition-opacity duration-150 hover:opacity-85 active:scale-95 sm:h-10"
                                aria-label="停止生成"
                                title="停止生成"
                            >
                                停止
                                <StopIcon className="h-3.5 w-3.5"/>
                            </ComposerPrimitive.Cancel>
                        ) : (
                            <ComposerPrimitive.Send
                                className="inline-flex h-11 items-center justify-center gap-1 rounded-full bg-[var(--contrast-bg)] px-6 text-[14px] font-medium text-[var(--contrast-fg)] shadow-sm transition-opacity duration-150 hover:opacity-85 active:scale-95 sm:h-10 sm:px-5 sm:text-[13px]"
                                aria-label="发送"
                                title="发送"
                            >
                                发送
                                <ArrowUpIcon className="h-4 w-4"/>
                            </ComposerPrimitive.Send>
                        )}
                    </div>
                </div>
            </div>
        </div>
    );
}

function DraftAttachmentChip({attachment, onRemove}: {
    attachment: Attachment;
    onRemove: () => void;
}) {
    const [preview, setPreview] = useState<string | null>(null);
    const isImage = attachment.type === "image"
        && (attachment.contentType?.startsWith("image/") || attachment.file?.type.startsWith("image/"));

    useEffect(() => {
        if (!isImage || !attachment.file) {
            setPreview(null);
            return;
        }
        const url = URL.createObjectURL(attachment.file);
        setPreview(url);
        return () => URL.revokeObjectURL(url);
    }, [isImage, attachment.file]);

    const uploading = attachment.status.type === "running";
    const failed = attachment.status.type === "incomplete";
    const size = (attachment as Attachment & {size?: number}).size ?? attachment.file?.size ?? 0;

    return (
        <div
            title={failed && attachment.status.type === "incomplete" ? attachment.status.message : attachment.name}
            className={`flex max-w-[230px] items-center gap-2 rounded-[8px] border px-2 py-1.5 ${
                failed
                    ? "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]"
                    : "border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg)]"
            }`}
        >
            {preview ? (
                <img src={preview} alt={attachment.name} className="h-8 w-8 shrink-0 rounded-[5px] object-cover"/>
            ) : (
                <span className="flex h-8 w-8 shrink-0 items-center justify-center rounded-[5px] bg-[var(--fill-soft)] text-[10px] font-medium uppercase text-[var(--fg-muted)]">
                    {attachment.type === "document" ? "PDF" : "FILE"}
                </span>
            )}
            <span className="min-w-0 flex-1">
                <span className="block truncate text-[11px] font-medium leading-4">{attachment.name}</span>
                <span className="block text-[10px] leading-4 text-[var(--fg-muted)]">
                    {uploading ? "上传中…" : failed ? "上传失败" : formatFileSize(size)}
                </span>
            </span>
            <button
                type="button"
                aria-label={`移除附件 ${attachment.name}`}
                onClick={onRemove}
                className="flex h-6 w-6 shrink-0 items-center justify-center rounded-[4px] text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)]"
            >
                <CloseIcon className="h-3 w-3"/>
            </button>
        </div>
    );
}
