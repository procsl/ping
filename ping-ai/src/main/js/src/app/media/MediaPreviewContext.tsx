import {createContext, useCallback, useContext, useMemo, useState, type ReactNode} from "react";
import MediaPreviewModal from "./MediaPreviewModal";
import {fileIdFromUrl, type PreviewItem} from "./mediaTypes";

type MediaPreviewApi = {
    open: (item: PreviewItem, gallery?: PreviewItem[]) => void;
    openUrl: (url: string, name?: string) => void;
};

const MediaPreviewContext = createContext<MediaPreviewApi | null>(null);

const FALLBACK_API: MediaPreviewApi = {
    open: () => undefined,
    openUrl: () => undefined,
};

export function useMediaPreview(): MediaPreviewApi {
    return useContext(MediaPreviewContext) ?? FALLBACK_API;
}

export function MediaPreviewProvider({children}: {children: ReactNode}) {
    const [state, setState] = useState<{items: PreviewItem[]; index: number} | null>(null);

    const hydrateMetadata = useCallback((target: PreviewItem, originalUrl: string) => {
        const fileId = fileIdFromUrl(target.url);
        if (!fileId || target.contentType) {
            return;
        }
        fetch(`/v1/ai/files/${encodeURIComponent(fileId)}/metadata`, {credentials: "same-origin"})
            .then(res => (res.ok ? res.json() : null))
            .then(raw => {
                if (!raw || typeof raw !== "object") {
                    return;
                }
                const record = raw as Record<string, unknown>;
                setState(current => {
                    if (!current) {
                        return current;
                    }
                    const nextItems = current.items.map(item => {
                        if (item.url !== originalUrl) {
                            return item;
                        }
                        return {
                            ...item,
                            name: item.name || (typeof record.name === "string" ? record.name : undefined),
                            contentType: item.contentType
                                || (typeof record.content_type === "string" ? record.content_type : undefined),
                            size: item.size ?? (typeof record.size === "number" ? record.size : undefined),
                        };
                    });
                    return {...current, items: nextItems};
                });
            })
            .catch(() => undefined);
    }, []);

    const open = useCallback((item: PreviewItem, gallery?: PreviewItem[]) => {
        const list = gallery && gallery.length > 0 ? gallery : [item];
        const foundIndex = list.findIndex(entry => entry.url === item.url);
        const startIndex = foundIndex >= 0 ? foundIndex : 0;
        const normalizedItems = list.map(entry => entry.url === item.url ? {...entry, ...item} : entry);
        setState({items: normalizedItems, index: startIndex});
        hydrateMetadata(normalizedItems[startIndex], normalizedItems[startIndex].url);
    }, [hydrateMetadata]);

    const openUrl = useCallback((url: string, name?: string) => {
        open({url, name});
    }, [open]);

    const api = useMemo<MediaPreviewApi>(() => ({open, openUrl}), [open, openUrl]);

    return (
        <MediaPreviewContext.Provider value={api}>
            {children}
            {state && (
                <MediaPreviewModal
                    items={state.items}
                    index={state.index}
                    onIndexChange={next => setState(current => current ? {...current, index: next} : current)}
                    onClose={() => setState(null)}
                />
            )}
        </MediaPreviewContext.Provider>
    );
}
