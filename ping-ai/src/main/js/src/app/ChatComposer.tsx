import {useEffect, useState, useSyncExternalStore} from "react";
import {
    ComposerPrimitive,
    useAui,
    useAuiState,
} from "@assistant-ui/react";
import type {Attachment} from "@assistant-ui/react";
import type {AgentConfigView, ModelConfigView, ProviderCatalogGroup, SessionManager} from "../sdk";
import {ArrowUpIcon, AudioIcon, CloseIcon, PlusIcon, StopIcon, VideoIcon} from "./icons";
import {formatFileSize} from "./MessageAttachments";
import {useMediaPreview} from "./media/MediaPreviewContext";
import ModelPicker from "./ModelPicker";
import AgentSelect from "./AgentSelect";
import AttachmentRichInput from "./AttachmentRichInput";
import {isInlineAttachmentLabel} from "./attachmentMentions";
import {hasUploadingAttachment} from "../adapters/attachment-adapter";
import PromptQueueTray from "./PromptQueueTray";

type Props = {
    sdk: SessionManager;
    agents: AgentConfigView[];
    agentId: number | null;
    onAgentChange: (agentId: number) => void;
    models: ModelConfigView[];
    defaultModelId: number | null;
    modelId: number | null;
    modelName: string | null;
    onModelChange: (modelId: number | null, modelName: string | null) => void;
    catalog: ProviderCatalogGroup[] | null;
    fetchCatalog: (refresh?: boolean) => Promise<ProviderCatalogGroup[]>;
    reasoningEffort: string;
    onReasoningChange: (effort: string) => void;
    onSubmitFollowUp: (
        mode: "queue" | "steer",
        first: boolean,
        text: string,
        attachments: Attachment[],
    ) => Promise<void>;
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
    agents,
    agentId,
    onAgentChange,
    models,
    defaultModelId,
    modelId,
    modelName,
    onModelChange,
    catalog,
    fetchCatalog,
    reasoningEffort,
    onReasoningChange,
    onSubmitFollowUp,
}: Props) {
    const running = useSyncExternalStore(
        sdk.subscribe,
        () => sdk.getSnapshot().running,
    );
    const mobile = useIsMobile();
    const aui = useAui();
    const attachments = useAuiState(s => s.composer.attachments);
    const [dragging, setDragging] = useState(false);
    const [submittingFollowUp, setSubmittingFollowUp] = useState(false);
    const draftHasContent = useAuiState(s =>
        s.composer.text.trim().length > 0 || s.composer.attachments.length > 0);
    const attachmentUploading = useAuiState(s =>
        hasUploadingAttachment(s.composer.attachments));

    const submitFollowUp = async (mode: "queue" | "steer", first: boolean) => {
        if (submittingFollowUp || attachmentUploading) {
            return;
        }
        const state = aui.composer.getState();
        setSubmittingFollowUp(true);
        try {
            await onSubmitFollowUp(mode, first, state.text, [...state.attachments]);
            aui.composer.setText("");
            aui.composer.clearAttachments();
            document.querySelector<HTMLElement>(".aui-lexical-input")?.focus();
        } catch {
            // 错误已由上层提示，保留草稿
        } finally {
            setSubmittingFollowUp(false);
        }
    };

    const addFiles = (files: FileList | File[]) => {
        for (const file of Array.from(files)) {
            void aui.composer.addAttachment(file);
        }
    };


    return (
        <div className="relative shrink-0 px-4 pb-[calc(env(safe-area-inset-bottom)+12px)] pt-2.5 sm:px-6 md:pb-4 md:pt-1.5">
            <div className="mx-auto w-full max-w-[720px]">
                <PromptQueueTray sdk={sdk} busy={running}/>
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
                    className={`relative z-10 flex flex-col rounded-[16px] border px-2.5 pb-2 pt-2.5 shadow-[var(--card-shadow)] transition-colors duration-150 sm:rounded-[18px] sm:px-3.5 sm:pt-3 ${
                        dragging
                            ? "border-[var(--fg)] bg-[var(--fill-soft)]"
                            : "border-[var(--border)] bg-[var(--bg-surface)] focus-within:border-[var(--ring)]"
                    }`}
                >
                    {attachments.some(item => !isInlineAttachmentLabel(item.name)) && (
                        <div className="mb-2 flex flex-wrap gap-2 px-0.5">
                            <ComposerPrimitive.Attachments>
                                {({attachment}) => isInlineAttachmentLabel(attachment.name) ? <></> : (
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
                    <AttachmentRichInput
                        mobile={mobile}
                        busy={running}
                        attachmentUploading={attachmentUploading}
                        onFollowUpKey={(mode, first) => void submitFollowUp(mode, first)}
                        placeholder={dragging
                            ? "松开即可添加文件..."
                            : running
                                ? "添加后续消息，输入 / 使用命令，输入 @ 添加上下文..."
                                : "给 Agent 发消息..."}
                    />
                    <div className="mt-1 flex items-center justify-between gap-1.5">
                        <div className="no-scrollbar flex min-w-0 flex-1 items-center gap-0.5 overflow-x-auto">
                            <ComposerPrimitive.AddAttachment
                                multiple
                                className="flex h-8 w-8 shrink-0 items-center justify-center rounded-full text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] active:scale-95"
                                aria-label="上传文件"
                                title="上传图片、音频、视频、PDF 或文本文件（也可粘贴或拖入）"
                            >
                                <PlusIcon className="h-4 w-4"/>
                            </ComposerPrimitive.AddAttachment>
                            <AgentSelect
                                agents={agents}
                                value={agentId}
                                onChange={onAgentChange}
                            />
                            <ModelPicker
                                catalog={catalog}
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
                        <div className="flex shrink-0 items-center">
                            {running ? (
                                draftHasContent ? (
                                    <>
                                        <button
                                            type="button"
                                            aria-label="加入队列"
                                            title="加入队列（Ctrl+Enter 排队，Alt+Enter 插到队首）"
                                            disabled={submittingFollowUp || attachmentUploading}
                                            onClick={() => void submitFollowUp("queue", false)}
                                            className="mr-2.5 flex h-6 shrink-0 items-center gap-1.5 rounded-[4px] px-1.5 text-[13px] font-medium leading-5 text-[var(--fg-muted)] transition-colors hover:bg-[var(--fill-soft)] hover:text-[var(--fg)] disabled:cursor-not-allowed disabled:opacity-50"
                                        >
                                            <span>加入队列</span>
                                            <span className="hidden items-center gap-1 sm:flex">
                                                <kbd className="inline-flex h-[18px] min-w-[20px] items-center justify-center rounded-[4px] bg-[var(--fill)] px-1 text-[10px] font-medium leading-none text-[var(--fg-muted)]">
                                                    CTRL
                                                </kbd>
                                                <kbd className="inline-flex h-[18px] min-w-[18px] items-center justify-center rounded-[4px] bg-[var(--fill)] px-1 text-[11px] font-medium leading-none text-[var(--fg-muted)]">
                                                    ↵
                                                </kbd>
                                            </span>
                                        </button>
                                        <button
                                            type="button"
                                            aria-label="发送"
                                            title="引导到当前会话（Enter 发送但不中断，Ctrl+Enter 加入队列）"
                                            disabled={submittingFollowUp || attachmentUploading}
                                            onClick={() => void submitFollowUp("steer", false)}
                                            className="inline-flex h-9 w-9 items-center justify-center rounded-[10px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)] transition-opacity hover:opacity-85 active:scale-95 disabled:opacity-40"
                                        >
                                            <ArrowUpIcon className="h-4 w-4"/>
                                        </button>
                                    </>
                                ) : (
                                    <ComposerPrimitive.Cancel
                                        className="inline-flex h-9 w-9 items-center justify-center rounded-[10px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)] transition-opacity hover:opacity-85 active:scale-95"
                                        aria-label="停止生成"
                                        title="停止生成"
                                    >
                                        <StopIcon className="h-3.5 w-3.5"/>
                                    </ComposerPrimitive.Cancel>
                                )
                            ) : (
                                <span
                                    className="inline-flex"
                                    title={attachmentUploading ? "附件上传/处理中，完成后即可发送" : "发送"}
                                >
                                    <ComposerPrimitive.Send
                                        disabled={attachmentUploading || undefined}
                                        className="inline-flex h-9 w-9 items-center justify-center rounded-[10px] bg-[var(--contrast-bg)] text-[var(--contrast-fg)] transition-opacity hover:opacity-85 active:scale-95 disabled:cursor-not-allowed disabled:opacity-40"
                                        aria-label="发送"
                                    >
                                        <ArrowUpIcon className="h-4 w-4"/>
                                    </ComposerPrimitive.Send>
                                </span>
                            )}
                        </div>
                    </div>
                </ComposerPrimitive.Root>
            </div>
        </div>
    );
}

function DraftAttachmentChip({attachment, onRemove}: {
    attachment: Attachment;
    onRemove: () => void;
}) {
    const previewApi = useMediaPreview();
    const [previewUrl, setPreviewUrl] = useState<string | null>(null);
    const contentType = (attachment.contentType || attachment.file?.type || "").toLowerCase();
    const isImage = contentType.startsWith("image/") || attachment.type === "image";
    const isVideo = contentType.startsWith("video/");
    const isAudio = contentType.startsWith("audio/");

    useEffect(() => {
        if (!attachment.file || (!isImage && !isVideo)) {
            setPreviewUrl(null);
            return;
        }
        const url = URL.createObjectURL(attachment.file);
        setPreviewUrl(url);
        return () => URL.revokeObjectURL(url);
    }, [isImage, isVideo, attachment.file]);

    const uploading = attachment.status.type === "running";
    const failed = attachment.status.type === "incomplete";
    const size = (attachment as Attachment & {size?: number}).size ?? attachment.file?.size ?? 0;

    const openPreview = () => {
        if (previewUrl) {
            previewApi.open({url: previewUrl, name: attachment.name, contentType});
        }
    };

    const kindLabel = isImage ? "图片" : isVideo ? "视频" : isAudio ? "音频" : contentType.includes("pdf") ? "PDF" : null;

    return (
        <div
            title={failed && attachment.status.type === "incomplete" ? attachment.status.message : attachment.name}
            className={`flex max-w-[240px] items-center gap-2 rounded-[8px] border px-2 py-1.5 ${
                failed
                    ? "border-[var(--danger-border)] bg-[var(--danger-bg)] text-[var(--danger-fg)]"
                    : "border-[var(--border)] bg-[var(--bg-surface)] text-[var(--fg)]"
            }`}
        >
            <button
                type="button"
                onClick={openPreview}
                title={`${attachment.name} · 点击预览`}
                className="shrink-0 rounded-[5px]"
            >
                {previewUrl && isImage ? (
                    <img src={previewUrl} alt={attachment.name} className="h-8 w-8 rounded-[5px] object-cover"/>
                ) : isVideo ? (
                    <span className="flex h-8 w-8 items-center justify-center rounded-[5px] bg-[var(--fill-soft)] text-[var(--fg-muted)]">
                        <VideoIcon className="h-4 w-4"/>
                    </span>
                ) : isAudio ? (
                    <span className="flex h-8 w-8 items-center justify-center rounded-[5px] bg-[var(--fill-soft)] text-[var(--fg-muted)]">
                        <AudioIcon className="h-4 w-4"/>
                    </span>
                ) : (
                    <span className="flex h-8 w-8 items-center justify-center rounded-[5px] bg-[var(--fill-soft)] text-[10px] font-medium uppercase text-[var(--fg-muted)]">
                        {kindLabel || "FILE"}
                    </span>
                )}
            </button>
            <span className="min-w-0 flex-1">
                <span className="block truncate text-[11px] font-medium leading-4">{attachment.name}</span>
                <span className="block text-[10px] leading-4 text-[var(--fg-muted)]">
                    {uploading ? "上传/处理中…" : failed ? "上传失败" : `${kindLabel ? `${kindLabel} · ` : ""}${formatFileSize(size)}`}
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