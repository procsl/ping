import {useEffect, useRef} from "react";
import {LexicalComposerInput} from "@assistant-ui/react-lexical";
import {
    $createDirectiveNodeWithFormatter,
    $isDirectiveNode,
    type DirectiveChipProps,
} from "@assistant-ui/react-lexical";
import {useLexicalComposerContext} from "@lexical/react/LexicalComposerContext";
import {useAui, useAuiState} from "@assistant-ui/react";
import {
    $createTextNode,
    $getRoot,
    $getSelection,
    $insertNodes,
    $isElementNode,
    $isRangeSelection,
    COMMAND_PRIORITY_CRITICAL,
    KEY_ENTER_COMMAND,
    PASTE_COMMAND,
    type LexicalNode,
} from "lexical";
import {
    ATTACHMENT_DIRECTIVE_TYPE,
    allocatePastedLabel,
    attachmentFormatter,
    displayAttachmentMention,
} from "./attachmentMentions";
import {AudioIcon, CloseIcon, FileTextIcon, ImageIcon, VideoIcon} from "./icons";

export default function AttachmentRichInput({mobile, placeholder, busy, attachmentUploading, onFollowUpKey}: {
    mobile: boolean;
    placeholder?: string;
    busy?: boolean;
    attachmentUploading?: boolean;
    onFollowUpKey?: (mode: "queue" | "steer", first: boolean) => void;
}) {
    return (
        <LexicalComposerInput
            aria-label="消息输入框"
            className="max-h-56 min-h-[40px] w-full overflow-y-auto text-[15px] leading-[24px] text-[var(--fg)] sm:min-h-[52px] sm:text-[14px] sm:leading-[22px]"
            placeholder={placeholder ?? "给 Agent 发消息..."}
            submitMode={mobile || busy || attachmentUploading ? "none" : "enter"}
            formatter={attachmentFormatter}
            directiveChip={AttachmentMentionChip}
        >
            <PastedAttachmentPlugin/>
            {busy && onFollowUpKey && <FollowUpEnterPlugin onFollowUp={onFollowUpKey}/>}
        </LexicalComposerInput>
    );
}

function FollowUpEnterPlugin({onFollowUp}: {onFollowUp: (mode: "queue" | "steer", first: boolean) => void}) {
    const [editor] = useLexicalComposerContext();
    const ref = useRef(onFollowUp);
    ref.current = onFollowUp;

    useEffect(() => {
        return editor.registerCommand(KEY_ENTER_COMMAND, event => {
            const keyEvent = event as KeyboardEvent | null;
            if (keyEvent?.isComposing || keyEvent?.keyCode === 229 || keyEvent?.shiftKey) {
                return false;
            }
            keyEvent?.preventDefault();
            if (keyEvent?.ctrlKey || keyEvent?.metaKey) {
                ref.current("queue", false);
            } else if (keyEvent?.altKey) {
                ref.current("queue", true);
            } else {
                ref.current("steer", false);
            }
            return true;
        }, COMMAND_PRIORITY_CRITICAL);
    }, [editor]);

    return null;
}

function AttachmentMentionChip({directiveType, label}: DirectiveChipProps) {
    const [editor] = useLexicalComposerContext();
    const matched = useAuiState(s =>
        s.composer.attachments.find(item => item.name === label || item.name === label.slice(1)));
    const contentType = (matched?.contentType || matched?.file?.type || label).toLowerCase();
    const isImage = contentType.startsWith("image/");
    const isAudio = contentType.startsWith("audio/");
    const isVideo = contentType.startsWith("video/");
    const status = matched?.status.type;
    const uploading = status === "running";

    const removeNode = () => {
        editor.update(() => {
            const paragraphs = $getRoot().getChildren();
            for (const paragraph of paragraphs) {
                if (!$isElementNode(paragraph)) {
                    continue;
                }
                for (const child of paragraph.getChildren()) {
                    if ($isDirectiveNode(child)
                        && child.getDirectiveItem().type === directiveType
                        && child.getDirectiveItem().label === label) {
                        child.remove();
                        return;
                    }
                }
            }
        });
    };

    return (
        <span
            className={`mx-0.5 inline-flex items-center gap-1 rounded-[5px] px-1.5 py-0.5 text-[12px] leading-4 font-normal select-none ${
                status === "incomplete"
                    ? "bg-[var(--danger-bg)] text-[var(--danger-fg)]"
                    : "bg-[var(--fill)] text-[var(--fg)]"
            }`}
            title={uploading ? "上传中..." : label}
        >
            {isImage ? <ImageIcon className="h-3 w-3 shrink-0 text-[var(--fg-muted)]"/>
                : isAudio ? <AudioIcon className="h-3 w-3 shrink-0 text-[var(--fg-muted)]"/>
                    : isVideo ? <VideoIcon className="h-3 w-3 shrink-0 text-[var(--fg-muted)]"/>
                        : <FileTextIcon className="h-3 w-3 shrink-0 text-[var(--fg-muted)]"/>}
            <span>{displayAttachmentMention(label)}</span>
            <button
                type="button"
                aria-label={`移除附件 ${label}`}
                onMouseDown={event => {
                    event.preventDefault();
                    event.stopPropagation();
                }}
                onClick={event => {
                    event.preventDefault();
                    event.stopPropagation();
                    removeNode();
                }}
                className="ml-0.5 inline-flex h-3.5 w-3.5 shrink-0 items-center justify-center rounded-[3px] text-[var(--fg-faint)] transition-colors hover:bg-[var(--fill)] hover:text-[var(--fg)]"
            >
                <CloseIcon className="h-2.5 w-2.5"/>
            </button>
        </span>
    );
}

function PastedAttachmentPlugin() {
    const [editor] = useLexicalComposerContext();
    const aui = useAui();
    const seqRef = useRef(1);
    const prevCountsRef = useRef<Map<string, number>>(new Map());

    useEffect(() => {
        return editor.registerCommand(PASTE_COMMAND, (event) => {
            if (!(event instanceof ClipboardEvent) || !event.clipboardData) {
                return false;
            }
            const clipboard = event.clipboardData;
            const fromItems: File[] = [];
            for (const item of Array.from(clipboard.items ?? [])) {
                if (item.kind === "file") {
                    const file = item.getAsFile();
                    if (file) {
                        fromItems.push(file);
                    }
                }
            }
            const files = fromItems.length > 0 ? fromItems : Array.from(clipboard.files ?? []);
            if (files.length === 0) {
                return false;
            }
            event.preventDefault();
            event.stopPropagation();

            const used = new Set(aui.composer.getState().attachments.map(item => item.name));
            const labels: string[] = [];
            const namedFiles: File[] = [];
            for (const file of files) {
                const allocated = allocatePastedLabel(file, seqRef.current, used);
                seqRef.current = allocated.nextSeq;
                labels.push(allocated.label);
                namedFiles.push(new File([file], allocated.label, {
                    type: file.type || "image/png",
                    lastModified: Date.now(),
                }));
            }
            for (const namedFile of namedFiles) {
                void aui.composer.addAttachment(namedFile).catch(() => {});
            }

            editor.update(() => {
                if (!$isRangeSelection($getSelection())) {
                    $getRoot().selectEnd();
                }
                const nodes: LexicalNode[] = [];
                for (const label of labels) {
                    nodes.push($createDirectiveNodeWithFormatter({
                        id: label,
                        type: ATTACHMENT_DIRECTIVE_TYPE,
                        label,
                    }, attachmentFormatter));
                    nodes.push($createTextNode(" "));
                }
                $insertNodes(nodes);
            });
            return true;
        }, COMMAND_PRIORITY_CRITICAL);
    }, [aui, editor]);

    useEffect(() => {
        const collectCounts = (): Map<string, number> => {
            return editor.getEditorState().read(() => {
                const counts = new Map<string, number>();
                for (const paragraph of $getRoot().getChildren()) {
                    if (!$isElementNode(paragraph)) {
                        continue;
                    }
                    for (const child of paragraph.getChildren()) {
                        if ($isDirectiveNode(child)
                            && child.getDirectiveItem().type === ATTACHMENT_DIRECTIVE_TYPE) {
                            const key = child.getDirectiveItem().label;
                            counts.set(key, (counts.get(key) ?? 0) + 1);
                        }
                    }
                }
                return counts;
            });
        };
        prevCountsRef.current = collectCounts();

        return editor.registerUpdateListener(({tags, dirtyElements, dirtyLeaves}) => {
            if (dirtyElements.size === 0 && dirtyLeaves.size === 0) {
                return;
            }
            const current = collectCounts();
            if (tags.has("aui-sync")) {
                prevCountsRef.current = current;
                return;
            }
            const removedLabels: string[] = [];
            for (const [label, prevCount] of prevCountsRef.current) {
                const nextCount = current.get(label) ?? 0;
                if (nextCount < prevCount) {
                    for (let i = 0; i < prevCount - nextCount; i += 1) {
                        removedLabels.push(label);
                    }
                }
            }
            prevCountsRef.current = current;
            if (removedLabels.length === 0) {
                return;
            }
            queueMicrotask(() => {
                const attachments = aui.composer.getState().attachments;
                for (const label of removedLabels) {
                    const match = attachments.find(item => item.name === label);
                    if (match) {
                        void Promise.resolve(aui.composer.attachment({id: match.id}).remove()).catch(() => {});
                    }
                }
            });
        });
    }, [aui, editor]);

    return null;
}
